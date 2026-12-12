package com.inverseek.worker;

import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Proves role reassignment with one unchanged packaged artifact on one host. */
class PackagedWorkerIT {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private Path run;
    private Path jar;
    private JsonObject launch(String roles) throws Exception {
        Properties p = new Properties(); p.setProperty("host.id", "LOCAL-DEV"); p.setProperty("worker.id", "reassigned-worker");
        p.setProperty("roles", roles); p.setProperty("paths.data", run.resolve("data").toString().replace('\\','/'));
        p.setProperty("source.base-url", source); p.setProperty("ports.admin", "0");
        for (Role r : Role.values()) p.setProperty("ports." + r.label(), "0");
        Path config = run.resolve(roles.replace(',', '-') + ".properties");
        try (var writer = Files.newBufferedWriter(config)) { p.store(writer, "Packaged worker smoke test"); }
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", jar.toString(), "--config", config.toString())
                .redirectOutput(run.resolve(roles + ".jsonl").toFile()).redirectError(run.resolve(roles + ".stderr.log").toFile()).start();
        processes.add(child);
        Instant deadline = Instant.now().plusSeconds(30);
        Path runtime = run.resolve("data/runtime.json");
        while (Instant.now().isBefore(deadline)) {
            if (!child.isAlive()) fail("Worker exited: " + run.resolve(roles + ".stderr.log"));
            if (Files.exists(runtime)) {
                JsonObject state = JsonParser.parseString(Files.readString(runtime)).getAsJsonObject();
                if (state.get("pid").getAsLong() == child.pid()) return state;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Worker did not start: " + run);
    }
    private String source;
    private final List<Process> processes = new ArrayList<>();
    private HttpResponse<String> request(JsonObject state, String role, String path, boolean post) throws Exception {
        String base = state.getAsJsonObject("endpoints").get(role).getAsString();
        var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10)).header("X-Request-Id", "packaged-smoke");
        return client.send(post ? builder.POST(HttpRequest.BodyPublishers.noBody()).build() : builder.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private void stopLast() throws Exception {
        Process p = processes.get(processes.size()-1); p.destroy();
        if (!p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); p.waitFor(); }
    }
    @Test void sameJarPerformsIngestionIndexingAndSearchAfterRoleReassignment() throws Exception {
        run = Path.of("target", "worker-smoke-evidence", UUID.randomUUID().toString()).toAbsolutePath(); Files.createDirectories(run);
        jar = Path.of("target/inverseek-worker.jar").toAbsolutePath(); assertTrue(Files.isRegularFile(jar));
        HttpServer mirror = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] book = ("Title: Worker fixture\nAuthor: Test Author\nLanguage: English\n\n*** START OF THE PROJECT GUTENBERG EBOOK WORKER FIXTURE ***\nriver river mountain\n*** END OF THE PROJECT GUTENBERG EBOOK WORKER FIXTURE ***\n").getBytes(StandardCharsets.UTF_8);
        mirror.createContext("/", exchange -> { exchange.sendResponseHeaders(200, book.length); try (var out = exchange.getResponseBody()) { out.write(book); } });
        mirror.start(); source = "http://127.0.0.1:" + mirror.getAddress().getPort();
        List<JsonObject> evidence = new ArrayList<>();
        try {
            JsonObject ingestion = launch("ingestion"); evidence.add(ingestion);
            var ingest = request(ingestion,"ingestion","/ingest/9000001", true); assertTrue(ingest.statusCode() < 300, ingest.body());
            boolean done = false;
            for (int i=0; i<100; i++) {
                var status = request(ingestion,"ingestion","/ingest/status/9000001",false);
                if (status.statusCode() == 200 && JsonParser.parseString(status.body()).getAsJsonObject().get("status").getAsString().equals("available")) { done = true; break; }
                Thread.sleep(100);
            }
            assertTrue(done,"Ingestion did not complete"); stopLast();
            JsonObject indexing = launch("indexing"); evidence.add(indexing);
            var index = request(indexing,"indexing","/index/update/9000001",true); assertEquals(200,index.statusCode(),index.body()); stopLast();
            JsonObject search = launch("search"); evidence.add(search);
            var found = request(search,"search","/search?q=river",false); assertEquals(200,found.statusCode(),found.body());
            assertTrue(found.body().contains("9000001"),found.body());
            assertEquals(503,request(search,"admin","/internal/ready",false).statusCode()); stopLast();
            assertEquals(1,evidence.stream().map(s -> s.get("artifact_sha256").getAsString()).distinct().count());
            assertEquals(3,evidence.stream().map(s -> s.get("worker_instance_id").getAsString()).distinct().count());
            JsonObject combined = launch("ingestion,indexing,search"); evidence.add(combined);
            assertEquals(200,request(combined,"ingestion","/health",false).statusCode());
            assertEquals(200,request(combined,"indexing","/health",false).statusCode());
            assertEquals(200,request(combined,"search","/search?q=river",false).statusCode()); stopLast();
            Files.writeString(run.resolve("report.json"),new GsonBuilder().setPrettyPrinting().create().toJson(Map.of(
                    "scope","Single physical host; local baseline; no distributed availability claim", "result","PASS", "workers",evidence)));
        } finally {
            mirror.stop(0);
            for (Process p : processes) if (p.isAlive()) { p.destroyForcibly(); p.waitFor(); }
        }
    }
}

