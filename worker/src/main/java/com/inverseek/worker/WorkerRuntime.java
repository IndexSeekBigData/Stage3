package com.inverseek.worker;

import com.google.gson.GsonBuilder;
import io.javalin.Javalin;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Owns all role servers and future shared backend resources in one process. */
public final class WorkerRuntime implements AutoCloseable {
    private final NodeConfig config;
    private final RuntimeIdentity identity = RuntimeIdentity.create();
    private final WorkerTrace trace;
    private final List<Javalin> servers = new ArrayList<>();
    private final Deque<AutoCloseable> resources = new ArrayDeque<>();
    private final Map<String,Integer> boundPorts = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean started, closed;
    private com.inverseek.cluster.ClusterNode cluster;
    private FileChannel directoryChannel;
    private FileLock directoryLock;

    public WorkerRuntime(NodeConfig config) { this(config, WorkerTrace.jsonLines()); }
    WorkerRuntime(NodeConfig config, Consumer<Map<String,Object>> sink) {
        this.config = config; trace = new WorkerTrace(config, identity, sink);
    }
    /** Register a shared backend once, before starting role factories. */
    public synchronized <T extends AutoCloseable> T own(T resource) {
        if (closed || started) throw new IllegalStateException("Resources must be registered before startup");
        resources.push(resource); return resource;
    }
    public WorkerRuntime start() throws Exception { return start(null); }
    synchronized WorkerRuntime start(RoleFactory factory) throws Exception {
        if (started || closed) throw new IllegalStateException("Worker cannot be restarted in place");
        try {
            Files.createDirectories(config.dataDirectory());
            directoryChannel = FileChannel.open(config.dataDirectory().resolve(".worker.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            directoryLock = directoryChannel.tryLock();
            if (directoryLock == null) throw new IllegalStateException("Another worker owns this data directory");
            if(config.clusterConfigFile()!=null) {
                var clusterConfig=com.inverseek.cluster.ClusterConfig.load(config.clusterConfigFile());
                cluster=own(new com.inverseek.cluster.ClusterNode(clusterConfig,config,identity,trace::emit));
            }
            if(factory==null) factory=cluster==null ? RoleFactory.localBaseline() : (role,node) -> cluster.roleApp(role);
            for (Role role : Role.values()) if (config.roles().contains(role)) {
                Javalin app = factory.create(role, config); servers.add(app);
                trace.attach(app, role.label(), config.threads().get(role));
                app.start(config.bindHost(), config.ports().get(role));
                boundPorts.put(role.label(), app.port());
            }
            Javalin admin = Javalin.create(c -> {
                c.showJavalinBanner = false;
                c.jetty.threadPool = new org.eclipse.jetty.util.thread.QueuedThreadPool(config.adminThreads());
            });
            servers.add(admin); trace.attach(admin, "admin", config.adminThreads());
            if(cluster!=null) cluster.register(admin);
            var gson = new GsonBuilder().serializeNulls().create();
            admin.get("/internal/health", ctx -> ctx.contentType("application/json").result(gson.toJson(description())));
            admin.get("/internal/ready", ctx -> ctx.status(503).contentType("application/json").result(gson.toJson(Map.of("ready", false,
                    "reason", "Distributed generation backend is not configured", "worker_id", config.workerId()))));
            admin.start(config.bindHost(), config.adminPort()); boundPorts.put("admin", admin.port());
            if(cluster!=null) cluster.start();
            started = true;
            Path pending = config.dataDirectory().resolve("runtime.json.tmp");
            Files.writeString(pending, new GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(description()));
            try { Files.move(pending, config.dataDirectory().resolve("runtime.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(pending, config.dataDirectory().resolve("runtime.json"), StandardCopyOption.REPLACE_EXISTING); }
            trace.emit("worker_started", description()); return this;
        } catch (Exception e) { close(); throw e; }
    }
    public Map<String,Object> description() {
        Map<String,Object> result = new LinkedHashMap<>(trace.base("worker_status"));
        result.put("status", started && !closed ? "UP" : "STARTING");
        result.put("storage_mode", "local-baseline"); result.put("global_coordination", false);
        if(cluster!=null) result.putAll(cluster.status());
        result.put("distributed_ready", false); result.put("started_at", identity.startedAt());
        result.put("available_roles", Arrays.stream(Role.values()).map(Role::label).toList());
        result.put("java_version", System.getProperty("java.version")); result.put("ports", new LinkedHashMap<>(boundPorts));
        result.put("configuration", config.properties());
        Map<String,String> endpoints = new TreeMap<>();
        boundPorts.forEach((role,port) -> endpoints.put(role, NodeConfig.endpoint(config.advertiseHost(), port)));
        result.put("endpoints", endpoints); return result;
    }
    public synchronized int port(String role) { return boundPorts.get(role); }
    @Override public synchronized void close() {
        if (closed) return; closed = true;
        List<String> failures = new ArrayList<>();
        for (int i = servers.size() - 1; i >= 0; i--) try { servers.get(i).stop(); } catch (Exception e) { failures.add(e.toString()); }
        while (!resources.isEmpty()) try { resources.pop().close(); } catch (Exception e) { failures.add(e.toString()); }
        // Keep local storage excluded until every shared/background client has stopped.
        if(directoryLock!=null) try { directoryLock.close(); } catch(Exception e) { failures.add(e.toString()); }
        if(directoryChannel!=null) try { directoryChannel.close(); } catch(Exception e) { failures.add(e.toString()); }
        trace.emit("worker_stopped", Map.of("cleanup_errors", failures));
    }
}

