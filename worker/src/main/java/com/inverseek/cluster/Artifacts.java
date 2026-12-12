package com.inverseek.cluster;

import io.javalin.Javalin;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Durable immutable attempt outputs; partial temporary files are never served. */
public final class Artifacts {
    public static final int MAX_BYTES=32*1024*1024;
    private final Path directory;
    private final String host, machine;
    public Artifacts(Path directory,String host,String machine) throws IOException {
        this.directory=directory.toAbsolutePath().normalize(); this.host=host; this.machine=machine; Files.createDirectories(directory);
    }
    public static String sha(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    public static String utf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }
    public static String checksum(String key) {
        if(key==null || !key.matches("(?:raw|segment)-[0-9]{1,8}-[a-f0-9]{64}-[a-f0-9]{32}-[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid artifact key");
        return key.substring(key.length()-64);
    }
    public static byte[] readLimited(InputStream in) throws IOException {
        try(in) { byte[] bytes=in.readNBytes(MAX_BYTES+1); if(bytes.length>MAX_BYTES) throw new IOException("Artifact exceeds byte limit"); return bytes; }
    }
    public Replication.Receipt put(String key,byte[] bytes) throws IOException {
        String hash=checksum(key); if(bytes.length>MAX_BYTES || !hash.equals(sha(bytes))) throw new IllegalArgumentException("Artifact checksum/size mismatch");
        Path target=directory.resolve(key);
        if(Files.exists(target)) { if(!Arrays.equals(get(key),bytes)) throw new IOException("Immutable artifact conflict"); return receipt(key,bytes); }
        Path temporary=Files.createTempFile(directory,"write-",".partial");
        try {
            try(FileChannel channel=FileChannel.open(temporary,StandardOpenOption.WRITE)) {
                ByteBuffer buffer=ByteBuffer.wrap(bytes); while(buffer.hasRemaining()) channel.write(buffer); channel.force(true);
            }
            try { Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE); }
            catch(AtomicMoveNotSupportedException e) { throw new IOException("Artifact filesystem must support atomic rename",e); }
            catch(FileAlreadyExistsException e) { if(!Arrays.equals(get(key),bytes)) throw new IOException("Immutable artifact conflict",e); }
            if(!Arrays.equals(get(key),bytes)) throw new IOException("Stored bytes failed verification");
            return receipt(key,bytes);
        } finally { Files.deleteIfExists(temporary); }
    }
    public byte[] get(String key) throws IOException {
        String hash=checksum(key); byte[] bytes=readLimited(Files.newInputStream(directory.resolve(key)));
        if(!hash.equals(sha(bytes))) throw new IOException("Stored artifact is corrupt"); return bytes;
    }
    private Replication.Receipt receipt(String key,byte[] bytes) { return new Replication.Receipt(host,machine,key,sha(bytes),bytes.length); }
    public void register(Javalin admin) {
        admin.put("/internal/artifacts/{key}",ctx -> {
            byte[] bytes=readLimited(ctx.req().getInputStream());
            ctx.contentType("application/json").result(Consul.JSON.toJson(put(ctx.pathParam("key"),bytes)));
        });
        admin.get("/internal/artifacts/{key}",ctx -> {
            String key=ctx.pathParam("key"); byte[] bytes=get(key);
            ctx.header("X-Content-SHA256",sha(bytes)).contentType("application/octet-stream").result(bytes);
        });
    }
}
