package com.inverseek.cluster;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import static com.inverseek.cluster.Consul.op;

/** HTTP replication with deterministic placement and independently re-read copies. */
public final class Replication {
    public record Receipt(String hostId,String machineHostname,String key,String sha256,long bytes) { }
    public record Manifest(int schemaVersion,String contract,String placement,String taskId,int bookId,String revision,
                           int attempt,String token,String key,String sha256,long bytes,String bodySha256,List<Receipt> holders,String preparedAt) {
        public void validate() {
            if(schemaVersion!=1 || !contract.equals("inverseek-search-v1") || !Set.of("physical","process-simulation").contains(placement)
                    || holders==null || holders.size()!=2 || holders.stream().map(Receipt::hostId).distinct().count()!=2
                    || (placement.equals("physical") && holders.stream().map(Receipt::machineHostname).distinct().count()!=2)
                    || !Artifacts.checksum(key).equals(sha256) || bytes<1 || bytes>Artifacts.MAX_BYTES
                    || !revision.matches("[a-f0-9]{64}") || !bodySha256.matches("[a-f0-9]{64}") || !token.matches("[a-f0-9]{32}"))
                throw new IllegalArgumentException("Invalid replicated manifest or RF evidence");
            for(Receipt h:holders) if(h.hostId()==null || h.hostId().isBlank() || h.machineHostname()==null || h.machineHostname().isBlank()
                    || !h.key().equals(key) || !h.sha256().equals(sha256) || h.bytes()!=bytes) throw new IllegalArgumentException("Holder evidence mismatch");
        }
    }
    private final Map<String,URI> holders;
    private final String placement;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    public Replication(Map<String,URI> holders,String placement) { this.holders=Map.copyOf(holders); this.placement=placement; }
    public List<String> order(String key) {
        return holders.keySet().stream().sorted(Comparator.<String,String>comparing(host -> Artifacts.sha((key+"#"+host).getBytes(java.nio.charset.StandardCharsets.UTF_8))).reversed().thenComparing(Comparator.naturalOrder())).toList();
    }
    public byte[] fetch(Manifest manifest) throws Exception {
        manifest.validate();
        for(Receipt receipt:manifest.holders()) try { return fetch(receipt); } catch(Exception ignored) { }
        throw new java.io.IOException("No verified artifact copy is reachable");
    }
    private byte[] fetch(Receipt r) throws Exception {
        URI endpoint=holders.get(r.hostId()); if(endpoint==null) throw new java.io.IOException("Unknown holder");
        var response=HttpBytes.send(http,HttpRequest.newBuilder(endpoint.resolve("/internal/artifacts/"+r.key())).timeout(Duration.ofSeconds(10)).GET().build());
        byte[] bytes=response.body();
        if(response.statusCode()!=200 || bytes.length!=r.bytes() || !Artifacts.sha(bytes).equals(r.sha256())) throw new java.io.IOException("Remote artifact verification failed");
        return bytes;
    }
    private Receipt put(String host,String key,byte[] bytes) throws Exception {
        var response=HttpBytes.send(http,HttpRequest.newBuilder(holders.get(host).resolve("/internal/artifacts/"+key)).timeout(Duration.ofSeconds(10))
                .header("Content-Type","application/octet-stream").PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build());
        if(response.statusCode()!=200) throw new java.io.IOException("Replica write HTTP "+response.statusCode());
        Receipt r=Consul.JSON.fromJson(Artifacts.utf8(response.body()),Receipt.class);
        if(!r.hostId().equals(host) || !r.key().equals(key) || !r.sha256().equals(Artifacts.sha(bytes)) || r.bytes()!=bytes.length)
            throw new java.io.IOException("Replica receipt mismatch");
        if(!Arrays.equals(fetch(r),bytes)) throw new java.io.IOException("Replica reread mismatch"); return r;
    }
    private List<Receipt> writeCopies(String key,byte[] bytes) throws Exception {
        List<Receipt> copies=new ArrayList<>();
        for(String host:order(key)) try {
            Receipt receipt=put(host,key,bytes);
            if(placement.equals("physical") && copies.stream().anyMatch(r -> r.machineHostname().equals(receipt.machineHostname()))) continue;
            copies.add(receipt); if(copies.size()==2) return List.copyOf(copies);
        } catch(Exception ignored) { }
        throw new java.io.IOException("RF=2 could not be verified on distinct eligible hosts");
    }
    public Manifest replicate(TaskCoordinator.Claim claim,String kind,byte[] bytes,String bodyHash) throws Exception {
        var t=claim.task(); String hash=Artifacts.sha(bytes);
        String key=kind+"-"+t.bookId()+"-"+t.revision()+"-"+t.token()+"-"+hash;
        Manifest result=new Manifest(1,"inverseek-search-v1",placement,t.taskId(),t.bookId(),t.revision(),t.attempt(),t.token(),key,hash,bytes.length,bodyHash,writeCopies(key,bytes),Instant.now().toString());
        result.validate(); return result;
    }
    /** Holder metadata changes by CAS; the artifact identity/content never changes. */
    public boolean repair(Consul consul,Consul.Entry entry,String prefix) throws Exception {
        Manifest old=Consul.JSON.fromJson(entry.value(),Manifest.class); old.validate();
        int healthy=0; byte[] bytes=null;
        for(Receipt receipt:old.holders()) try { bytes=fetch(receipt); healthy++; } catch(Exception ignored) { }
        if(healthy==2) return false;
        String degradedAt=Instant.now().toString();
        if(bytes==null) throw new java.io.IOException("No surviving verified copy; no RF claim can be repaired");
        List<Receipt> copies=writeCopies(old.key(),bytes);
        if(new HashSet<>(copies).equals(new HashSet<>(old.holders()))) return false;
        Manifest repaired=new Manifest(old.schemaVersion(),old.contract(),old.placement(),old.taskId(),old.bookId(),old.revision(),old.attempt(),old.token(),old.key(),old.sha256(),old.bytes(),old.bodySha256(),copies,old.preparedAt());
        repaired.validate();
        return consul.transaction(List.of(op("check-index",entry.key(),entry.index(),null,null),op("set",entry.key(),null,null,repaired),
                op("cas",prefix+"repairs/"+UUID.randomUUID(),0L,null,Map.of("before",old,"after",repaired,"degraded_observed_at",degradedAt,"repair_prepared_at",Instant.now().toString()))));
    }
}
