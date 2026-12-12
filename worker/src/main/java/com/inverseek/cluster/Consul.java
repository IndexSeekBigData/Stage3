package com.inverseek.cluster;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Small bounded Consul HTTP adapter. Reads used for authority are consistent. */
public final class Consul {
    public static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private final URI base;
    private final String token;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    public record Entry(String key, long index, String session, String value) { }
    public Consul(URI base, String token) { this.base = base; this.token = token; }
    private record Reply(int statusCode,String body) { }
    private Reply send(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(base.resolve("/v1/" + path)).timeout(Duration.ofSeconds(5)).header("Content-Type","application/json");
        if (token != null && !token.isBlank()) b.header("X-Consul-Token",token);
        var response=HttpBytes.send(http,b.method(method,body==null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build());
        return new Reply(response.statusCode(),Artifacts.utf8(response.body()));
    }
    private static void success(Reply r) throws IOException {
        if (r.statusCode() != 200) throw new IOException("Consul HTTP " + r.statusCode());
    }
    public List<Entry> list(String prefix) throws Exception {
        var r = send("GET", "kv/" + key(prefix) + "?recurse&consistent",null);
        if (r.statusCode()==404) return List.of(); success(r);
        List<Entry> entries = new ArrayList<>();
        for (JsonElement element : JsonParser.parseString(r.body()).getAsJsonArray()) {
            JsonObject e=element.getAsJsonObject();
            entries.add(new Entry(e.get("Key").getAsString(), e.get("ModifyIndex").getAsLong(),
                    e.has("Session") && !e.get("Session").isJsonNull() ? e.get("Session").getAsString() : "",
                    e.get("Value").isJsonNull() ? "" : new String(Base64.getDecoder().decode(e.get("Value").getAsString()), StandardCharsets.UTF_8)));
        }
        return entries;
    }
    public Optional<Entry> get(String key) throws Exception { return list(key).stream().filter(e -> e.key().equals(key)).findFirst(); }
    public String session(String name) throws Exception {
        var r=send("PUT","session/create",JSON.toJson(Map.of("Name",name,"TTL","15s","LockDelay","0s","Behavior","release","Checks",List.of())));
        success(r); return JsonParser.parseString(r.body()).getAsJsonObject().get("ID").getAsString();
    }
    public boolean renew(String session) throws Exception { return send("PUT","session/renew/"+key(session),null).statusCode()==200; }
    public void destroy(String session) throws Exception { success(send("PUT","session/destroy/"+key(session),null)); }
    public boolean transaction(List<Map<String,Object>> operations) throws Exception {
        if (operations.size()>64) throw new IllegalArgumentException("Consul transaction exceeds 64 operations");
        var r=send("PUT","txn",JSON.toJson(operations)); if(r.statusCode()==409) return false; success(r); return true;
    }
    public static Map<String,Object> op(String verb, String key, Long index, String session, Object value) {
        Map<String,Object> fields=new LinkedHashMap<>(); fields.put("Verb",verb); fields.put("Key",key(key));
        if(index!=null) fields.put("Index",index); if(session!=null) fields.put("Session",session);
        if(value!=null) fields.put("Value",Base64.getEncoder().encodeToString(JSON.toJson(value).getBytes(StandardCharsets.UTF_8)));
        return Map.of("KV",fields);
    }
    private static String key(String value) {
        if(!value.matches("[A-Za-z0-9._/-]+") || value.contains("..") || value.startsWith("/")) throw new IllegalArgumentException("Unsafe Consul key");
        return value;
    }
}
