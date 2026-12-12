package com.inverseek.worker;

import com.google.gson.JsonParser;
import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import static org.junit.jupiter.api.Assertions.*;

class WorkerTest {
    @TempDir Path temp;
    NodeConfig config(String roles) {
        Properties p = new Properties(); p.setProperty("host.id", "LOCAL-DEV"); p.setProperty("worker.id", "worker-a");
        p.setProperty("roles", roles); p.setProperty("paths.data", "store"); p.setProperty("ports.admin", "0");
        for (Role r : Role.values()) p.setProperty("ports." + r.label(), "0");
        return NodeConfig.from(p, temp);
    }
    @Test void validatesConfigAndResolvesPathsFromFileDirectory() throws Exception {
        NodeConfig c = config("search"); assertEquals(temp.resolve("store"), c.dataDirectory());
        Properties canonical = new Properties(); canonical.putAll(c.properties());
        assertEquals(c, NodeConfig.from(canonical, temp.resolve("unrelated")));
        canonical.setProperty("roles", "search,search"); assertThrows(IllegalArgumentException.class, () -> NodeConfig.from(canonical, temp));
        canonical.setProperty("roles", "search"); canonical.setProperty("unexpected", "x");
        assertThrows(IllegalArgumentException.class, () -> NodeConfig.from(canonical, temp)); canonical.remove("unexpected");
        canonical.setProperty("ports.search", "7100"); canonical.setProperty("ports.admin", "7100");
        assertThrows(IllegalArgumentException.class, () -> NodeConfig.from(canonical, temp));
        canonical.setProperty("ports.admin", "0"); canonical.setProperty("advertise.host", "0.0.0.0");
        assertThrows(IllegalArgumentException.class, () -> NodeConfig.from(canonical, temp));
        assertEquals("http://[::1]:7100", NodeConfig.endpoint("::1", 7100));
    }
    @Test void healthDoesNotPretendToBeDistributedReadinessAndTraceIncludesIdentity() throws Exception {
        List<Map<String,Object>> events = new CopyOnWriteArrayList<>();
        try (WorkerRuntime runtime = new WorkerRuntime(config("search"), events::add).start()) {
            try (WorkerRuntime duplicate = new WorkerRuntime(config("search"), events::add)) {
                assertThrows(Exception.class, duplicate::start);
            }
            var client = HttpClient.newHttpClient();
            var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + runtime.port("admin") + "/internal/health"))
                    .header("X-Request-Id", "test-request").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode()); assertEquals("test-request", response.headers().firstValue("X-Request-Id").orElseThrow());
            assertEquals("worker-a", response.headers().firstValue("X-Worker-Id").orElseThrow());
            assertFalse(JsonParser.parseString(response.body()).getAsJsonObject().get("distributed_ready").getAsBoolean());
            var ready = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + runtime.port("admin") + "/internal/ready")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(503, ready.statusCode());
        }
        assertTrue(events.stream().anyMatch(e -> "test-request".equals(e.get("request_id")) && e.containsKey("index_generation") && e.get("index_generation") == null));
        try (WorkerRuntime restarted = new WorkerRuntime(config("search"), events::add).start()) { assertTrue(restarted.port("search") > 0); }
    }
    @Test void failedRoleStartupReleasesPortsResourcesAndDataLock() throws Exception {
        List<Javalin> apps = new ArrayList<>(); boolean[] cleaned = {false};
        WorkerRuntime runtime = new WorkerRuntime(config("ingestion,indexing"), e -> {});
        runtime.own(() -> {
            try(var channel=java.nio.channels.FileChannel.open(config("search").dataDirectory().resolve(".worker.lock"),StandardOpenOption.WRITE)) {
                assertThrows(java.nio.channels.OverlappingFileLockException.class,channel::tryLock,
                        "Data lock must outlive shared/background resource cleanup");
            }
            cleaned[0] = true;
        });
        assertThrows(Exception.class, () -> runtime.start((role,c) -> {
            if (role == Role.INDEXING) throw new IllegalStateException("injected failure");
            Javalin app = Javalin.create(); apps.add(app); return app;
        }));
        assertTrue(cleaned[0]);
        try (WorkerRuntime restarted = new WorkerRuntime(config("search"), e -> {}).start()) { assertTrue(restarted.port("admin") > 0); }
    }
}
