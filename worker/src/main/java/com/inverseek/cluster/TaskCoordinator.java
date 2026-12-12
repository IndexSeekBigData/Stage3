package com.inverseek.cluster;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import static com.inverseek.cluster.Consul.op;

/** One authoritative record per (kind, book, revision), with immutable attempt history. */
public final class TaskCoordinator {
    public enum Kind { INGESTION, INDEXING }
    public enum State { PENDING, RUNNING, COMPLETED, FAILED }
    public record Task(String taskId, Kind kind, int bookId, String revision, String sourceUrl, State state,
                       int attempt, int cycleStart, String owner, String token, String session, String error, String updatedAt) { }
    public record Claim(Task task, long index) { }
    private final Consul consul;
    private final String prefix;
    private final String placement;
    public TaskCoordinator(Consul consul, String prefix) {
        this(consul,prefix,"physical");
    }
    public TaskCoordinator(Consul consul, String prefix, String placement) {
        validateNamespace(prefix);
        this.consul=consul; this.prefix=prefix+"/"; this.placement=placement;
    }
    public static void validateNamespace(String prefix) {
        if(!prefix.matches("[A-Za-z0-9][A-Za-z0-9_/-]{0,100}") || prefix.contains("..") || prefix.endsWith("/")) throw new IllegalArgumentException("Invalid cluster prefix");
    }
    public static String id(Kind kind, int book, String revision) {
        if(book<1 || book>10_000_000 || revision==null || !revision.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid book/revision");
        return kind.name().toLowerCase(Locale.ROOT)+"/"+book+"/"+revision;
    }
    private String taskKey(String id) { return prefix+"tasks/"+id; }
    public String namespace() { return prefix; }
    public List<Task> tasks() throws Exception {
        return consul.list(prefix+"tasks/").stream().map(e -> Consul.JSON.fromJson(e.value(),Task.class)).toList();
    }
    public Optional<Task> task(String id) throws Exception { return consul.get(taskKey(id)).map(e -> Consul.JSON.fromJson(e.value(),Task.class)); }
    public Task submit(int book, String revision, URI source) throws Exception {
        if(!Set.of("http","https").contains(source.getScheme()) || source.getHost()==null || source.getUserInfo()!=null || source.getFragment()!=null)
            throw new IllegalArgumentException("Source must be an absolute HTTP(S) URL without credentials/fragment");
        Task t=pending(Kind.INGESTION,book,revision,source.toString());
        if(consul.transaction(List.of(op("cas",taskKey(t.taskId()),0L,null,t)))) return t;
        Task existing=task(t.taskId()).orElseThrow();
        if(!existing.sourceUrl().equals(source.toString())) throw new IllegalArgumentException("Task identity already has another source URL");
        return existing;
    }
    private static Task pending(Kind kind,int book,String revision,String source) {
        return new Task(id(kind,book,revision),kind,book,revision,source,State.PENDING,0,0,null,null,null,null,Instant.now().toString());
    }
    public Optional<Claim> claim(String id,String session,String owner) throws Exception {
        var entry=consul.get(taskKey(id)); if(entry.isEmpty()) return Optional.empty();
        var e=entry.get(); Task t=Consul.JSON.fromJson(e.value(),Task.class);
        if(!e.session().isEmpty() || t.state()==State.COMPLETED || t.state()==State.FAILED) return Optional.empty();
        if(t.attempt()-t.cycleStart()>=3) {
            Task failed=copy(t,State.FAILED,t.attempt(),null,null,null,"Automatic attempt budget exhausted");
            consul.transaction(List.of(op("check-index",e.key(),e.index(),null,null),op("set",e.key(),null,null,failed),
                    op("cas",history(t,"expired"),0L,null,Map.of("event","expired","task",t,"terminal",true,"observed_at",Instant.now().toString()))));
            return Optional.empty();
        }
        String token=UUID.randomUUID().toString().replace("-","");
        Task running=copy(t,State.RUNNING,t.attempt()+1,owner,token,session,null);
        List<Map<String,Object>> operations=new ArrayList<>();
        operations.add(op("check-index",e.key(),e.index(),null,null)); operations.add(op("lock",e.key(),null,session,running));
        if(t.state()==State.RUNNING) operations.add(op("cas",history(t,"expired"),0L,null,Map.of("event","expired","task",t,"observed_at",Instant.now().toString())));
        operations.add(op("cas",history(running,"started"),0L,null,Map.of("event","started","task",running)));
        if(!consul.transaction(operations)) return Optional.empty();
        var current=consul.get(e.key()).orElseThrow(); Task actual=Consul.JSON.fromJson(current.value(),Task.class);
        if(!token.equals(actual.token()) || !session.equals(current.session())) return Optional.empty();
        return Optional.of(new Claim(running,current.index()));
    }
    private Task copy(Task t,State state,int attempt,String owner,String token,String session,String error) {
        return new Task(t.taskId(),t.kind(),t.bookId(),t.revision(),t.sourceUrl(),state,attempt,t.cycleStart(),owner,token,session,error,Instant.now().toString());
    }
    private String history(Task t,String suffix) { return prefix+"attempts/"+t.taskId()+"/"+t.attempt()+"-"+t.token()+"/"+suffix; }
    public boolean fail(Claim claim,String message) throws Exception {
        Task t=claim.task(); State state=t.attempt()-t.cycleStart()>=3 ? State.FAILED : State.PENDING;
        Task next=copy(t,state,t.attempt(),null,null,null,message.substring(0,Math.min(500,message.length())));
        return consul.transaction(List.of(op("check-session",taskKey(t.taskId()),null,t.session(),null),
                op("check-index",taskKey(t.taskId()),claim.index(),null,null), op("unlock",taskKey(t.taskId()),null,t.session(),next),
                op("cas",history(t,"failed"),0L,null,Map.of("event","failed","task",next,"owner_token",t.token()))));
    }
    /** Atomically confirm RF evidence, finish the owned task, and enqueue its dependent work. */
    public boolean complete(Claim claim, Replication.Manifest manifest) throws Exception {
        Task t=claim.task();
        manifest.validate();
        String artifactKind=t.kind()==Kind.INGESTION ? "raw" : "segment";
        if(!manifest.placement().equals(placement) || manifest.bookId()!=t.bookId() || !manifest.revision().equals(t.revision())
                || !manifest.taskId().equals(t.taskId()) || !manifest.token().equals(t.token()) || manifest.attempt()!=t.attempt()
                || !manifest.key().equals(artifactKind+"-"+t.bookId()+"-"+t.revision()+"-"+t.token()+"-"+manifest.sha256())
                || (t.kind()==Kind.INGESTION && !manifest.sha256().equals(t.revision())))
            throw new IllegalArgumentException("Output is not from this attempt");
        String kind=t.kind()==Kind.INGESTION ? "documents" : "segments";
        String manifestKey=prefix+kind+"/"+t.bookId()+"/"+t.revision();
        Task done=copy(t,State.COMPLETED,t.attempt(),t.owner(),t.token(),t.session(),null);
        List<Map<String,Object>> operations=new ArrayList<>(List.of(
                op("check-session",taskKey(t.taskId()),null,t.session(),null), op("check-index",taskKey(t.taskId()),claim.index(),null,null),
                op("cas",manifestKey,0L,null,manifest), op("unlock",taskKey(t.taskId()),null,t.session(),done),
                op("cas",history(t,"confirmed"),0L,null,Map.of("event","confirmed","task",done,"manifest",manifest)),
                op("cas",prefix+"receipts/"+t.taskId(),0L,null,Map.of("task",done,"manifest",manifest,"confirmation_prepared_at",Instant.now().toString()))));
        if(t.kind()==Kind.INGESTION) {
            Task dependent=pending(Kind.INDEXING,t.bookId(),t.revision(),t.sourceUrl());
            operations.add(op("cas",taskKey(dependent.taskId()),0L,null,dependent));
        } else {
            var document=documentEntry(t);
            var input=Consul.JSON.fromJson(document.value(),Replication.Manifest.class); input.validate();
            if(!manifest.bodySha256().equals(input.bodySha256())) throw new IllegalArgumentException("Segment body does not match the confirmed document");
            operations.add(op("check-index",prefix+"documents/"+t.bookId()+"/"+t.revision(),document.index(),null,null));
        }
        return consul.transaction(operations);
    }
    private Consul.Entry documentEntry(Task task) throws Exception { return consul.get(prefix+"documents/"+task.bookId()+"/"+task.revision()).orElseThrow(() -> new IllegalStateException("No confirmed document")); }
    public Replication.Manifest document(Task t) throws Exception { return Consul.JSON.fromJson(documentEntry(t).value(),Replication.Manifest.class); }
    public boolean resume(String id) throws Exception {
        var e=consul.get(taskKey(id)).orElseThrow(); Task t=Consul.JSON.fromJson(e.value(),Task.class);
        if(!e.session().isEmpty() || t.state()!=State.FAILED) return false;
        Task resumed=new Task(t.taskId(),t.kind(),t.bookId(),t.revision(),t.sourceUrl(),State.PENDING,t.attempt(),t.attempt(),null,null,null,null,Instant.now().toString());
        return consul.transaction(List.of(op("check-index",e.key(),e.index(),null,null),op("set",e.key(),null,null,resumed),
                op("cas",prefix+"resumes/"+t.taskId()+"/"+UUID.randomUUID(),0L,null,Map.of("task",resumed,"previous_error",Objects.toString(t.error(),"")))));
    }
    public List<Consul.Entry> audit(String section) throws Exception {
        if(!Set.of("receipts","attempts","resumes","documents","segments","repairs").contains(section)) throw new IllegalArgumentException("Invalid audit section");
        return consul.list(prefix+section+"/");
    }
}
