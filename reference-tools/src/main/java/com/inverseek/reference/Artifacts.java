package com.inverseek.reference;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

final class Artifacts {
    static final String CONTRACT = "inverseek-search-v1";
    static final Gson JSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private Artifacts() {}

    static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }

    static String sha(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String sha(Path path) throws IOException { return sha(Files.readAllBytes(path)); }

    static Path inside(Path root, String relative) throws IOException {
        require(!relative.isBlank() && !relative.contains("\\") && !relative.contains(":"), "Invalid relative path");
        Path child = Path.of(relative);
        require(!child.isAbsolute(), "Absolute bundle path");
        for (Path part : child) require(!part.toString().equals(".."), "Parent traversal in bundle path");
        Path realRoot = root.toRealPath();
        Path resolved = realRoot.resolve(child).normalize().toRealPath();
        require(resolved.startsWith(realRoot) && Files.isRegularFile(resolved), "File outside bundle or missing");
        return resolved;
    }

    static JsonObject read(Path path) throws IOException {
        // Gson otherwise accepts duplicate members and silently keeps the last.
        try (var reader = new com.google.gson.stream.JsonReader(Files.newBufferedReader(path, StandardCharsets.UTF_8))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement value = readValue(reader);
            require(reader.peek() == com.google.gson.stream.JsonToken.END_DOCUMENT, "Trailing JSON content");
            return value.getAsJsonObject();
        }
    }

    private static JsonElement readValue(com.google.gson.stream.JsonReader reader) throws IOException {
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                var obj = new JsonObject(); reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName(); require(!obj.has(name), "Duplicate JSON member: " + name);
                    obj.add(name, readValue(reader));
                }
                reader.endObject(); yield obj;
            }
            case BEGIN_ARRAY -> {
                var array = new JsonArray(); reader.beginArray();
                while (reader.hasNext()) array.add(readValue(reader));
                reader.endArray(); yield array;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> { reader.nextNull(); yield JsonNull.INSTANCE; }
            default -> throw new IllegalArgumentException("Invalid JSON value");
        };
    }

    static byte[] canonical(JsonElement element) {
        return (JSON.toJson(sorted(element)) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static JsonElement sorted(JsonElement value) {
        if (value.isJsonObject()) {
            var result = new JsonObject();
            new TreeSet<>(value.getAsJsonObject().keySet()).forEach(k -> result.add(k, sorted(value.getAsJsonObject().get(k))));
            return result;
        }
        if (value.isJsonArray()) {
            var result = new JsonArray(); value.getAsJsonArray().forEach(x -> result.add(sorted(x))); return result;
        }
        return value;
    }

    static JsonObject object(Object... fields) {
        var result = new JsonObject();
        for (int i = 0; i < fields.length; i += 2) result.add((String) fields[i], JSON.toJsonTree(fields[i + 1]));
        return result;
    }

    static void contract(JsonObject value) {
        require(value.get("schema_version").getAsInt() == 1, "Unsupported schema");
        require(value.get("contract_id").getAsString().equals(CONTRACT), "Unsupported semantic contract");
    }

    static void exact(Path target, byte[] bytes) throws IOException {
        if (Files.exists(target)) {
            require(Arrays.equals(Files.readAllBytes(target), bytes), "Refusing to overwrite changed artifact: " + target);
            return;
        }
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path temporary = Files.createTempFile(target.toAbsolutePath().getParent(), ".reference-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temporary); }
    }

    static void json(Path target, JsonElement value) throws IOException { exact(target, canonical(value)); }
}
