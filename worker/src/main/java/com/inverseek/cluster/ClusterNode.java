package com.inverseek.cluster;

import com.inverseek.worker.*;
import io.javalin.Javalin;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiConsumer;

/** Common document/segment pipeline, independent of both search backends. */
public final class ClusterNode implements AutoCloseable {
    private final ClusterConfig config;
    private final NodeConfig node;
    private final RuntimeIdentity identity;
    private final Consul consul;
    private final TaskCoordinator coordinator;
    private final Artifacts artifacts;
    private final Replication replication;
    private final HttpClient sourceHttp=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final BiConsumer<String,Map<String,?>> events;
    private final ScheduledExecutorService timers=Executors.newScheduledThreadPool(2,r -> new Thread(r,"cluster-timer"));
    private final ExecutorService tasks;
    private final Set<String> active=ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile String session;
    public ClusterNode(ClusterConfig config,NodeConfig node,RuntimeIdentity identity,BiConsumer<String,Map<String,?>> events) throws Exception {
        this.config=config; this.node=node; this.identity=identity; this.events=events;
        consul=new Consul(config.consulUrl(),System.getenv(config.tokenEnvironment()));
        coordinator=new TaskCoordinator(consul,config.namespace(),config.placement());
        replication=new Replication(config.holders(),config.placement());
        artifacts=new Artifacts(node.dataDirectory().resolve("objects"),node.hostId(),identity.machineHostname());
        tasks=Executors.newFixedThreadPool(config.taskThreads(),r -> new Thread(r,"cluster-task"));
    }
    private void event(String name,Map<String,?> extra) { events.accept(name,extra); }
    public Map<String,Object> status() {
        return Map.of("storage_mode","replicated-http", "global_coordination",true,"placement",config.placement(),
                "distinct_machine_names_required",config.placement().equals("physical"),"session_active",session!=null,"task_threads",config.taskThreads(),"active_tasks",active.size());
    }
    public void start() {
        timers.scheduleWithFixedDelay(this::heartbeat,0,3,TimeUnit.SECONDS);
        timers.scheduleWithFixedDelay(this::poll,100,config.pollMs(),TimeUnit.MILLISECONDS);
        // Repairs share the bounded task pool and cannot make the poller unbounded.
        timers.scheduleWithFixedDelay(this::scheduleRepair,config.repairSeconds(),config.repairSeconds(),TimeUnit.SECONDS);
    }
    private void heartbeat() {
        if(closed.get()) return;
        try {
            if(session==null) { session=consul.session(node.workerId()+"/"+identity.instanceId()); event("session_created",Map.of("session",session)); }
            else if(!consul.renew(session)) { session=null; event("session_lost",Map.of("reason","Consul rejected renewal")); }
        } catch(Exception e) { session=null; event("coordination_unavailable",Map.of("operation","renew","error",e.toString())); }
    }
    private void poll() {
        String ownerSession=session; if(closed.get() || ownerSession==null) return;
        try {
            for(var task:coordinator.tasks()) {
                if(active.size()>=config.taskThreads()) break;
                Role role=task.kind()==TaskCoordinator.Kind.INGESTION ? Role.INGESTION : Role.INDEXING;
                if(!node.roles().contains(role) || task.state()==TaskCoordinator.State.COMPLETED || task.state()==TaskCoordinator.State.FAILED || !active.add(task.taskId())) continue;
                try { tasks.execute(() -> execute(task,ownerSession,role)); } catch(RejectedExecutionException e) { active.remove(task.taskId()); }
            }
        } catch(Exception e) { event("coordination_unavailable",Map.of("operation","poll","error",e.toString())); }
    }
    private void execute(TaskCoordinator.Task task,String ownerSession,Role role) {
        TaskCoordinator.Claim claim=null;
        try {
            var acquired=coordinator.claim(task.taskId(),ownerSession,node.workerId()+"/"+identity.instanceId());
            if(acquired.isEmpty()) return; claim=acquired.get(); var t=claim.task();
            Map<String,Object> trace=new LinkedHashMap<>(); trace.put("task_id",t.taskId()); trace.put("request_id",t.taskId()); trace.put("role",role.label());
            trace.put("instance_id",identity.roleInstance(role.label())); trace.put("attempt",t.attempt()); trace.put("token",t.token()); trace.put("session",t.session()); trace.put("index_generation",null);
            event("task_started",trace);
            byte[] output; String bodyHash;
            if(t.kind()==TaskCoordinator.Kind.INGESTION) {
                var response=HttpBytes.send(sourceHttp,HttpRequest.newBuilder(URI.create(t.sourceUrl())).timeout(Duration.ofSeconds(30)).GET().build());
                byte[] raw=response.body();
                if(response.statusCode()!=200 || !Artifacts.sha(raw).equals(t.revision())) throw new java.io.IOException("Source HTTP/revision verification failed");
                var split=com.inverseek.ingestion.BookParser.split(t.bookId(),Artifacts.utf8(raw));
                bodyHash=Artifacts.sha(split.body().getBytes(StandardCharsets.UTF_8)); output=raw;
            } else {
                var document=coordinator.document(t); byte[] raw=replication.fetch(document);
                if(!Artifacts.sha(raw).equals(t.revision())) throw new java.io.IOException("Document revision mismatch");
                var split=com.inverseek.ingestion.BookParser.split(t.bookId(),Artifacts.utf8(raw));
                bodyHash=Artifacts.sha(split.body().getBytes(StandardCharsets.UTF_8));
                if(!bodyHash.equals(document.bodySha256())) throw new java.io.IOException("Parsed body checksum mismatch");
                var metadata=com.inverseek.indexing.HeaderParser.parseContent(split.header());
                Map<String,Object> segment=new TreeMap<>(); segment.put("schema_version",1); segment.put("contract","inverseek-search-v1");
                segment.put("book_id",t.bookId()); segment.put("revision",t.revision()); segment.put("body_sha256",bodyHash);
                segment.put("title",metadata.title()); segment.put("author",metadata.author()); segment.put("author_normalized",com.inverseek.indexing.HeaderParser.normalizeAuthor(metadata.author()));
                segment.put("language",metadata.language()); segment.put("year",null); segment.put("terms",new TreeMap<>(com.inverseek.indexing.Tokenizer.tokenize(split.body())));
                output=(Consul.JSON.toJson(segment)+"\n").getBytes(StandardCharsets.UTF_8);
            }
            if(!ownerSession.equals(session)) throw new IllegalStateException("Local ownership renewal is uncertain");
            var manifest=replication.replicate(claim,t.kind()==TaskCoordinator.Kind.INGESTION ? "raw" : "segment",output,bodyHash);
            trace.put("output_sha256",manifest.sha256()); trace.put("holders",manifest.holders());
            if(!coordinator.complete(claim,manifest)) {
                // A benign input-metadata CAS conflict must not leave our renewable task locked forever.
                // The same ownership/index guards make this a no-op if another owner already took over.
                trace.put("retry_state_released",coordinator.fail(claim,"Commit rejected by ownership/input guards"));
                event("task_commit_rejected",trace); return;
            }
            event("task_confirmed",trace);
        } catch(Exception e) {
            if(claim!=null) try { coordinator.fail(claim,e.toString()); } catch(Exception ignored) { /* Authority uncertainty leaves work for expiry/takeover. */ }
            event("task_error",Map.of("task_id",task.taskId(),"attempt",claim==null ? 0 : claim.task().attempt(),
                    "token",claim==null ? "" : claim.task().token(),"role",role.label(),"error",e.toString()));
        } finally { active.remove(task.taskId()); }
    }
    private void scheduleRepair() {
        if(closed.get() || session==null || active.size()>=config.taskThreads() || !active.add("__repair__")) return;
        try { tasks.execute(() -> {
            try {
                for(String section:List.of("documents","segments")) for(var entry:coordinator.audit(section)) {
                    if(closed.get()) return;
                    try { if(replication.repair(consul,entry,coordinator.namespace())) event("replica_repaired",Map.of("manifest_key",entry.key())); }
                    catch(Exception e) { event("replication_degraded",Map.of("manifest_key",entry.key(),"observed_at",Instant.now().toString(),"error",e.toString())); }
                }
            } catch(Exception e) { event("repair_error",Map.of("error",e.toString())); } finally { active.remove("__repair__"); }
        }); } catch(RejectedExecutionException e) { active.remove("__repair__"); }
    }
    public Javalin roleApp(Role role) {
        Javalin app=Javalin.create(c -> { c.showJavalinBanner=false; c.jetty.threadPool=new org.eclipse.jetty.util.thread.QueuedThreadPool(node.threads().get(role)); });
        app.get("/health",ctx -> ctx.contentType("application/json").result(Consul.JSON.toJson(status())));
        if(role==Role.INGESTION) app.post("/ingest/{book_id}",ctx -> {
            int book=Integer.parseInt(ctx.pathParam("book_id")); String revision=ctx.queryParam("revision");
            String source=node.sourceBaseUrl()+"/cache/epub/"+book+"/pg"+book+".txt";
            var task=coordinator.submit(book,revision,URI.create(source)); ctx.status(202).contentType("application/json").result(Consul.JSON.toJson(task));
        });
        // Search remains unavailable until a generation backend is implemented; never read the mutable baseline here.
        if(role==Role.SEARCH) for(String path:List.of("/search","/books/{id}","/search/filters"))
            app.get(path,ctx -> ctx.status(503).contentType("application/json").result("{\"error\":\"generation_unavailable\"}"));
        if(role==Role.INDEXING) app.get("/index/status",ctx -> ctx.contentType("application/json").result(Consul.JSON.toJson(coordinator.tasks().stream().filter(t -> t.kind()==TaskCoordinator.Kind.INDEXING).toList())));
        errors(app); return app;
    }
    public void register(Javalin admin) {
        artifacts.register(admin);
        admin.get("/internal/cluster",ctx -> ctx.contentType("application/json").result(Consul.JSON.toJson(status())));
        admin.post("/internal/tasks",ctx -> {
            com.google.gson.JsonObject input;
            try {
                input=com.google.gson.JsonParser.parseString(Artifacts.utf8(Artifacts.readLimited(ctx.req().getInputStream()))).getAsJsonObject();
                if(!input.keySet().equals(Set.of("book_id","revision","source_url")) || !input.get("book_id").toString().matches("[1-9][0-9]{0,7}")
                        || !input.get("revision").isJsonPrimitive() || !input.get("revision").getAsJsonPrimitive().isString()
                        || !input.get("source_url").isJsonPrimitive() || !input.get("source_url").getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("Expected numeric book_id and string revision/source_url");
            } catch(RuntimeException e) { throw new IllegalArgumentException("Invalid task JSON",e); }
            var task=coordinator.submit(input.get("book_id").getAsInt(),input.get("revision").getAsString(),URI.create(input.get("source_url").getAsString()));
            ctx.attribute("worker.task",task.taskId());
            ctx.status(202).contentType("application/json").result(Consul.JSON.toJson(task));
        });
        admin.get("/internal/tasks",ctx -> ctx.contentType("application/json").result(Consul.JSON.toJson(coordinator.tasks())));
        admin.post("/internal/tasks/resume",ctx -> {
            String id=ctx.queryParam("task_id"); ctx.status(coordinator.resume(id)?200:409).contentType("application/json").result("{}");
        });
        admin.get("/internal/audit/{section}",ctx -> ctx.contentType("application/json").result(Consul.JSON.toJson(coordinator.audit(ctx.pathParam("section")))));
        errors(admin);
    }
    private void errors(Javalin app) {
        app.exception(IllegalArgumentException.class,(e,ctx) -> ctx.status(400).contentType("application/json").result(Consul.JSON.toJson(Map.of("error","invalid_request","message",Objects.toString(e.getMessage(),"")))));
        app.exception(Exception.class,(e,ctx) -> {
            event("internal_api_error",Map.of("path",ctx.path(),"error",e.toString()));
            ctx.status(503).contentType("application/json").result("{\"error\":\"dependency_or_storage_unavailable\"}");
        });
    }
    @Override public void close() {
        if(!closed.compareAndSet(false,true)) return;
        timers.shutdownNow(); tasks.shutdownNow();
        try { tasks.awaitTermination(15,TimeUnit.SECONDS); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        String old=session; session=null;
        if(old!=null) try { consul.destroy(old); } catch(Exception ignored) { /* TTL eventually releases locks. */ }
    }
}
