package com.inverseek.cluster;

import com.inverseek.worker.*;
import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Real Consul, real HTTP, simulated logical hosts on one physical test machine. */
@EnabledIfEnvironmentVariable(named="CONSUL_BINARY",matches=".+")
class ClusterIT {
    Path temp;
    private Process agent;
    private Consul consul;
    private final List<WorkerRuntime> workers=new ArrayList<>();
    private final HttpClient http=HttpClient.newHttpClient();
    private String prefix;
    private static int port() throws Exception {
        // Consul gossip needs UDP as well as TCP; Windows may reserve UDP ranges independently.
        for(int i=0;i<100;i++) {
            int port=ThreadLocalRandom.current().nextInt(12000,45000);
            try(var tcp=new java.net.ServerSocket(port,0,InetAddress.getByName("127.0.0.1"));
                var udp=new java.net.DatagramSocket(new InetSocketAddress("127.0.0.1",port))) { return port; }
            catch(java.io.IOException ignored) { }
        }
        throw new java.io.IOException("No free TCP/UDP test port found");
    }
    @BeforeEach void startConsul() throws Exception {
        temp=Path.of("target","coordination-evidence",UUID.randomUUID().toString()).toAbsolutePath(); Files.createDirectories(temp);
        int httpPort=port(); Map<String,Object> ports=new HashMap<>();
        ports.put("http",httpPort); ports.put("server",port()); ports.put("serf_lan",port()); ports.put("serf_wan",port());
        ports.put("dns",-1); ports.put("grpc",-1); ports.put("grpc_tls",-1); ports.put("https",-1);
        Path config=temp.resolve("consul.json");
        Files.writeString(config,Consul.JSON.toJson(Map.of("ports",ports,"bind_addr","127.0.0.1","client_addr","127.0.0.1","node_name","inverseek-test-"+UUID.randomUUID())));
        agent=new ProcessBuilder(System.getenv("CONSUL_BINARY"),"agent","-dev","-config-file="+config)
                .redirectOutput(temp.resolve("consul.log").toFile()).redirectErrorStream(true).start();
        consul=new Consul(URI.create("http://127.0.0.1:"+httpPort),null); prefix="tests/"+UUID.randomUUID();
        Instant deadline=Instant.now().plusSeconds(20);
        while(true) try { consul.list(prefix); break; } catch(Exception e) {
            if(!agent.isAlive() || Instant.now().isAfter(deadline)) throw new AssertionError(Files.readString(temp.resolve("consul.log")),e);
            Thread.sleep(100);
        }
        consulUrl="http://127.0.0.1:"+httpPort;
    }
    private String consulUrl;
    @AfterEach void cleanup() throws Exception {
        for(var worker:workers) worker.close();
        if(agent!=null) { agent.destroy(); if(!agent.waitFor(5,TimeUnit.SECONDS)) { agent.destroyForcibly(); agent.waitFor(); } }
    }
    private static final String REV="a".repeat(64);
    private TaskCoordinator coordinator() { return new TaskCoordinator(consul,prefix,"process-simulation"); }
    private Replication.Manifest manifest(TaskCoordinator.Claim claim) {
        var t=claim.task(); String kind=t.kind()==TaskCoordinator.Kind.INGESTION?"raw":"segment";
        String key=kind+"-"+t.bookId()+"-"+t.revision()+"-"+t.token()+"-"+REV;
        return new Replication.Manifest(1,"inverseek-search-v1","process-simulation",t.taskId(),t.bookId(),t.revision(),t.attempt(),t.token(),key,REV,10,REV,
                List.of(new Replication.Receipt("H1","same-machine",key,REV,10),new Replication.Receipt("H2","same-machine",key,REV,10)),Instant.now().toString());
    }
    @Test void raceExpiryFencingAtomicDependenciesAndExplicitResume() throws Exception {
        var c=coordinator(); var t=c.submit(9000001,REV,URI.create("http://127.0.0.1:8090/book"));
        String s1=consul.session("first"); ExecutorService racers=Executors.newFixedThreadPool(8);
        List<Future<Optional<TaskCoordinator.Claim>>> results=new ArrayList<>();
        try { for(int i=0;i<8;i++) results.add(racers.submit(() -> c.claim(t.taskId(),s1,"worker-one"))); }
        finally { racers.shutdown(); }
        List<TaskCoordinator.Claim> claims=new ArrayList<>(); for(var result:results) result.get().ifPresent(claims::add);
        assertEquals(1,claims.size()); var stale=claims.get(0);
        consul.destroy(s1);
        String s2=consul.session("takeover"); var current=c.claim(t.taskId(),s2,"worker-two").orElseThrow();
        assertEquals(2,current.task().attempt()); assertNotEquals(stale.task().token(),current.task().token());
        assertFalse(c.complete(stale,manifest(stale)),"Expired owner must not publish");
        assertTrue(c.audit("documents").isEmpty()); assertEquals(1,c.tasks().size(),"No indexing task before document commit");
        assertTrue(c.complete(current,manifest(current)));
        assertEquals(2,c.tasks().size()); assertEquals(1,c.audit("documents").size()); assertEquals(1,c.audit("receipts").size());
        assertFalse(c.complete(current,manifest(current)),"A completed attempt cannot publish twice");
        var index=c.tasks().stream().filter(x -> x.kind()==TaskCoordinator.Kind.INDEXING).findFirst().orElseThrow();
        for(int i=0;i<3;i++) {
            var claim=c.claim(index.taskId(),s2,"worker-two").orElseThrow(); assertTrue(c.fail(claim,"injected failure"));
        }
        assertEquals(TaskCoordinator.State.FAILED,c.task(index.taskId()).orElseThrow().state());
        assertTrue(c.claim(index.taskId(),s2,"worker-two").isEmpty()); int history=c.audit("attempts").size();
        assertTrue(c.resume(index.taskId())); assertFalse(c.resume(index.taskId()));
        var resumed=c.claim(index.taskId(),s2,"worker-two").orElseThrow(); assertEquals(4,resumed.task().attempt());
        assertTrue(c.audit("attempts").size()>history); assertEquals(1,c.audit("resumes").size());
        assertTrue(c.fail(resumed,"still unavailable"));
        assertEquals(TaskCoordinator.State.PENDING,c.task(index.taskId()).orElseThrow().state());
    }
    @Test void actualTtlExpiryPermitsTakeoverAndRejectsLateCommit() throws Exception {
        var c=coordinator(); var t=c.submit(9000002,REV,URI.create("http://127.0.0.1:8090/book"));
        String session=consul.session("no-renewal"); var old=c.claim(t.taskId(),session,"stalled").orElseThrow();
        Instant deadline=Instant.now().plusSeconds(55); Optional<TaskCoordinator.Claim> acquired=Optional.empty();
        String replacement=consul.session("replacement");
        while(Instant.now().isBefore(deadline)) {
            consul.renew(replacement); acquired=c.claim(t.taskId(),replacement,"new-worker"); if(acquired.isPresent()) break;
            Thread.sleep(250);
        }
        assertTrue(acquired.isPresent(),"TTL is not an exact deadline, but takeover must eventually become possible");
        assertFalse(c.complete(old,manifest(old))); assertTrue(c.complete(acquired.orElseThrow(),manifest(acquired.orElseThrow())));
    }
    private Path nodeFile(String host,String roles,int admin,Path cluster) throws Exception {
        Properties p=new Properties(); p.setProperty("host.id",host); p.setProperty("worker.id",host.toLowerCase(Locale.ROOT)+"-worker");
        p.setProperty("roles",roles); p.setProperty("paths.data",temp.resolve(host).toString().replace('\\','/'));
        p.setProperty("cluster.config",cluster.toString().replace('\\','/')); p.setProperty("ports.admin",Integer.toString(admin));
        for(Role r:Role.values()) p.setProperty("ports."+r.label(),"0");
        Path path=temp.resolve(host+".properties"); try(var writer=Files.newBufferedWriter(path)) { p.store(writer,"Integration test simulation"); } return path;
    }
    @Test void remotePipelineRequiresTwoCopiesRepairsSurvivorAndRejectsCorruptSource() throws Exception {
        HttpServer source=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        byte[] raw=Files.readAllBytes(Path.of("../datasets/fixtures/raw/9000001-base.txt"));
        byte[] replacement=Files.readAllBytes(Path.of("../datasets/fixtures/raw/9000001-replacement.txt"));
        source.createContext("/book",e -> { e.sendResponseHeaders(200,raw.length); try(var out=e.getResponseBody()){out.write(raw);} }); source.start();
        source.createContext("/replacement",e -> { e.sendResponseHeaders(200,replacement.length); try(var out=e.getResponseBody()){out.write(replacement);} });
        try {
            Map<String,URI> holders=new TreeMap<>(); for(String host:List.of("H1","H2","H3")) holders.put(host,URI.create("http://127.0.0.1:"+port()));
            Path cluster=temp.resolve("cluster.properties");
            Files.writeString(cluster,"consul.url="+consulUrl+"\nnamespace="+prefix+"\nplacement=process-simulation\ntasks.poll-ms=100\nreplication.repair-seconds=300\nholders="+
                    holders.entrySet().stream().map(e -> e.getKey()+"="+e.getValue()).reduce((a,b)->a+","+b).orElseThrow()+"\n");
            Map<String,WorkerRuntime> byHost=new HashMap<>();
            int i=0; for(String host:holders.keySet()) {
                String roles= i++==0 ? "ingestion" : host.equals("H2") ? "indexing" : "search";
                WorkerRuntime worker=new WorkerRuntime(NodeConfig.load(nodeFile(host,roles,holders.get(host).getPort(),cluster))).start(); workers.add(worker); byHost.put(host,worker);
            }
            var c=coordinator(); String revision=Artifacts.sha(raw);
            for(String invalid:List.of("{}","{\"book_id\":1.5,\"revision\":\""+revision+"\",\"source_url\":\"http://127.0.0.1/book\"}","not-json")) {
                var rejected=http.send(HttpRequest.newBuilder(holders.get("H1").resolve("/internal/tasks")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(invalid)).build(),HttpResponse.BodyHandlers.ofString());
                assertEquals(400,rejected.statusCode(),rejected.body());
            }
            String body=Consul.JSON.toJson(Map.of("book_id",9000001,"revision",revision,"source_url","http://127.0.0.1:"+source.getAddress().getPort()+"/book"));
            var accepted=http.send(HttpRequest.newBuilder(holders.get("H1").resolve("/internal/tasks")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(202,accepted.statusCode(),accepted.body());
            String indexId=TaskCoordinator.id(TaskCoordinator.Kind.INDEXING,9000001,revision);
            Instant deadline=Instant.now().plusSeconds(30);
            while(Instant.now().isBefore(deadline) && c.task(indexId).map(t -> t.state()!=TaskCoordinator.State.COMPLETED).orElse(true)) Thread.sleep(100);
            assertEquals(TaskCoordinator.State.COMPLETED,c.task(indexId).orElseThrow().state());
            assertEquals(2,c.audit("receipts").size());
            String revised=Artifacts.sha(replacement);
            c.submit(9000001,revised,URI.create("http://127.0.0.1:"+source.getAddress().getPort()+"/replacement"));
            String revisedIndex=TaskCoordinator.id(TaskCoordinator.Kind.INDEXING,9000001,revised);
            deadline=Instant.now().plusSeconds(15);
            while(Instant.now().isBefore(deadline) && c.task(revisedIndex).map(t -> t.state()!=TaskCoordinator.State.COMPLETED).orElse(true)) Thread.sleep(100);
            assertEquals(TaskCoordinator.State.COMPLETED,c.task(revisedIndex).orElseThrow().state());
            assertEquals(2,c.audit("documents").size()); assertEquals(2,c.audit("segments").size()); assertEquals(4,c.audit("receipts").size());
            var bad=c.submit(9000002,REV,URI.create("http://127.0.0.1:"+source.getAddress().getPort()+"/book"));
            deadline=Instant.now().plusSeconds(15);
            while(Instant.now().isBefore(deadline) && c.task(bad.taskId()).orElseThrow().state()!=TaskCoordinator.State.FAILED) Thread.sleep(100);
            assertEquals(TaskCoordinator.State.FAILED,c.task(bad.taskId()).orElseThrow().state());
            assertEquals(3,c.task(bad.taskId()).orElseThrow().attempt());
            assertEquals(2,c.audit("documents").size()); assertEquals(4,c.audit("receipts").size());
            var document=c.document(c.task(indexId).orElseThrow()); var replication=new Replication(holders,"process-simulation");
            assertArrayEquals(raw,replication.fetch(document));
            var segmentEntry=c.audit("segments").get(0); var segment=Consul.JSON.fromJson(segmentEntry.value(),Replication.Manifest.class);
            JsonObject data=JsonParser.parseString(Artifacts.utf8(replication.fetch(segment))).getAsJsonObject();
            assertEquals(revision,data.get("revision").getAsString());
            var split=com.inverseek.ingestion.BookParser.split(9000001,Artifacts.utf8(raw));
            assertEquals(Consul.JSON.toJsonTree(new TreeMap<>(com.inverseek.indexing.Tokenizer.tokenize(split.body()))),data.get("terms"));
            var revisedEntry=c.audit("segments").stream().filter(e -> e.key().endsWith(revised)).findFirst().orElseThrow();
            var revisedSegment=Consul.JSON.fromJson(revisedEntry.value(),Replication.Manifest.class);
            JsonObject revisedData=JsonParser.parseString(Artifacts.utf8(replication.fetch(revisedSegment))).getAsJsonObject();
            assertNotEquals(data.get("terms"),revisedData.get("terms")); assertNotEquals(data.get("title"),revisedData.get("title"));
            assertEquals(1,document.holders().stream().map(Replication.Receipt::machineHostname).distinct().count(),"Simulation must remain explicit");
            String lost=document.holders().get(0).hostId(); byHost.get(lost).close();
            var entry=c.audit("documents").get(0); assertTrue(replication.repair(consul,entry,c.namespace()));
            var repaired=c.document(c.task(indexId).orElseThrow()); assertTrue(repaired.holders().stream().noneMatch(r -> r.hostId().equals(lost)));
            assertEquals(2,repaired.holders().size()); assertArrayEquals(raw,replication.fetch(repaired));
            // A new reader needs no manual file copy, and a single remaining holder cannot authorize new work.
            String other=repaired.holders().get(0).hostId(); byHost.get(other).close();
            var isolated=new TaskCoordinator(consul,prefix+"-single-copy","process-simulation");
            String session=consul.session("one-copy-attempt"); var another=isolated.submit(9000002,revision,URI.create("http://127.0.0.1:"+source.getAddress().getPort()+"/book"));
            var claim=isolated.claim(another.taskId(),session,"new-worker").orElseThrow();
            assertThrows(Exception.class,()->replication.replicate(claim,"raw",raw,Artifacts.sha(split.body().getBytes(StandardCharsets.UTF_8))));
            assertEquals(2,c.audit("documents").size());
            assertTrue(isolated.audit("documents").isEmpty()); assertEquals(1,isolated.tasks().size());
        } finally { source.stop(0); }
    }
}
