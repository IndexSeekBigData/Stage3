package com.inverseek.worker;

import com.google.gson.GsonBuilder;
import io.javalin.Javalin;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

final class WorkerTrace {
    static final String GENERATION_ATTRIBUTE = "inverseek.worker.index_generation";
    private final NodeConfig config;
    private final RuntimeIdentity identity;
    private final Consumer<Map<String,Object>> sink;

    WorkerTrace(NodeConfig config, RuntimeIdentity identity, Consumer<Map<String,Object>> sink) {
        this.config = config; this.identity = identity; this.sink = sink;
    }
    static Consumer<Map<String,Object>> jsonLines() {
        var gson = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
        return event -> System.out.println(gson.toJson(event));
    }
    Map<String,Object> base(String event) {
        Map<String,Object> fields = new LinkedHashMap<>();
        fields.put("schema_version", 1); fields.put("event", event); fields.put("timestamp", Instant.now().toString());
        fields.put("host_id", config.hostId()); fields.put("machine_hostname", identity.machineHostname());
        fields.put("worker_id", config.workerId()); fields.put("worker_instance_id", identity.instanceId());
        fields.put("pid", identity.pid()); fields.put("artifact_sha256", identity.artifactSha256());
        fields.put("assigned_roles", config.roles().stream().map(Role::label).sorted().toList());
        return fields;
    }
    void emit(String event, Map<String,?> extra) {
        Map<String,Object> fields = base(event); fields.putAll(extra); sink.accept(Collections.unmodifiableMap(fields));
    }
    static String correlation(String raw) {
        return raw != null && raw.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}") ? raw : null;
    }
    void attach(Javalin app, String role, int threads) {
        app.before(ctx -> {
            String request = correlation(ctx.header("X-Request-Id"));
            if (request == null) request = UUID.randomUUID().toString();
            String task = correlation(ctx.header("X-Task-Id"));
            if (task == null && ctx.method().name().equals("POST") && (ctx.path().startsWith("/ingest/") || ctx.path().startsWith("/index")))
                task = UUID.randomUUID().toString();
            ctx.attribute("worker.request", request); ctx.attribute("worker.task", task); ctx.attribute("worker.start", System.nanoTime());
            ctx.header("X-Request-Id", request); ctx.header("X-Host-Id", config.hostId());
            ctx.header("X-Worker-Id", config.workerId()); ctx.header("X-Backend-Instance", identity.roleInstance(role));
        });
        app.after(ctx -> {
            Map<String,Object> values = new LinkedHashMap<>();
            values.put("role", role); values.put("instance_id", identity.roleInstance(role)); values.put("http_max_threads", threads);
            values.put("request_id", ctx.attribute("worker.request")); values.put("task_id", ctx.attribute("worker.task"));
            values.put("attempt", null); // Assigned by the future global task coordinator, not trusted from a client header.
            values.put("index_generation", ctx.attribute(GENERATION_ATTRIBUTE));
            values.put("method", ctx.method().name()); values.put("path", ctx.path()); values.put("status", ctx.statusCode());
            Long start = ctx.attribute("worker.start");
            values.put("elapsed_ms", start == null ? null : (System.nanoTime() - start) / 1_000_000.0);
            emit("request_completed", values);
        });
    }
}
