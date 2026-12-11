package com.inverseek.reference;

import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import static com.inverseek.reference.Artifacts.*;

public final class Main {
    private Main() {}
    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("--help")) {
            System.out.println("verify --bundle DIR --work NEW_DIR\nprepare --source DIR --selection CSV --out DIR --work NEW_DIR [--base-count 1000 --update-count 200 --queries 200]");
            return;
        }
        Map<String,String> options = new LinkedHashMap<>();
        for (int i = 1; i < args.length; i += 2) {
            require(i + 1 < args.length && args[i].startsWith("--"), "Expected --option value pairs");
            require(options.put(args[i].substring(2), args[i + 1]) == null, "Duplicate option");
        }
        Set<String> allowed = args[0].equals("verify") ? Set.of("bundle", "work")
                : Set.of("source", "selection", "out", "work", "base-count", "update-count", "queries");
        require(allowed.containsAll(options.keySet()), "Unknown option");
        JsonObject result;
        if (args[0].equals("verify")) result = verify(path(options, "bundle"), freshWork(path(options, "work")));
        else if (args[0].equals("prepare")) result = prepare(path(options, "source"), path(options, "selection"), path(options, "out"),
                freshWork(path(options, "work")), Integer.parseInt(options.getOrDefault("base-count", "1000")),
                Integer.parseInt(options.getOrDefault("update-count", "200")), Integer.parseInt(options.getOrDefault("queries", "200")));
        else throw new IllegalArgumentException("Unknown command: " + args[0]);
        System.out.println(JSON.toJson(result));
    }

    private static Path path(Map<String,String> options, String name) {
        require(options.containsKey(name), "Missing --" + name); return Path.of(options.get(name)).toAbsolutePath().normalize();
    }

    private static Path freshWork(Path work) throws Exception {
        require(!Files.exists(work), "Work directory must not exist: " + work); Files.createDirectories(work); return work;
    }

    static JsonArray queries(Path root, JsonObject bundle) throws Exception {
        Path file = inside(root, bundle.get("queries").getAsString());
        require(sha(file).equals(bundle.get("query_set_sha256").getAsString()), "Query checksum mismatch");
        var data = read(file); contract(data); var queries = data.getAsJsonArray("queries");
        Set<String> ids = new HashSet<>();
        for (var element : queries) require(ids.add(element.getAsJsonObject().get("query_id").getAsString()), "Duplicate query ID");
        require(!ids.isEmpty(), "Empty query set"); return queries;
    }

    static JsonObject verify(Path root, Path work) throws Exception {
        var bundle = read(inside(root, "bundle.json")); require(bundle.get("schema_version").getAsInt() == 1, "Unsupported bundle");
        var corpus = Corpus.load(root, bundle.get("corpus_manifest").getAsString());
        JsonArray queries = queries(root, bundle); Set<String> seen = new HashSet<>(); int cases = 0;
        for (var element : bundle.getAsJsonArray("generations")) {
            var descriptor = element.getAsJsonObject(); Path path = inside(root, descriptor.get("manifest").getAsString());
            String generation = sha(path);
            require(generation.equals(descriptor.get("generation_id").getAsString()) && !seen.contains(generation), "Generation digest mismatch or duplicate");
            var parent = descriptor.get("parent_generation_id");
            require(parent.isJsonNull() || seen.contains(parent.getAsString()), "Unknown generation parent");
            var selected = Corpus.generation(read(path), corpus);
            var oracle = new Oracle(selected, work.resolve(generation + ".db"));
            oracle.verifyExpected(queries, read(inside(root, descriptor.get("expected").getAsString())), generation,
                    bundle.get("query_set_sha256").getAsString());
            oracle.crossCheckSql(queries, work.resolve(generation + ".db"));
            seen.add(generation); cases += queries.size();
        }
        require(!seen.isEmpty(), "Empty generations");
        return object("schema_version", 1, "validation", "java-parser-independent-scorer-and-sql", "document_revisions", corpus.revisions().size(),
                "generations", seen.size(), "query_cases_checked", cases, "status", "passed");
    }

    static JsonObject prepare(Path source, Path selection, Path output, Path work, int bases, int additions, int queryCount) throws Exception {
        require(bases > 0 && additions > 0, "Both base and update counts must be positive");
        require(!output.equals(source) && !output.startsWith(source) && !source.startsWith(output), "Source and output must be separate trees");
        var documents = Corpus.importSelection(source, selection, output, bases, additions);
        String corpusHash = sha(output.resolve("corpus-manifest.csv"));
        var base = documents.stream().filter(d -> d.split().equals("base")).toList();
        var queryData = new Oracle(base, work.resolve("query-config.db")).generateQueries(queryCount);
        json(output.resolve("queries.json"), queryData); String queryHash = sha(output.resolve("queries.json"));
        List<JsonObject> descriptors = new ArrayList<>(); String parent = null;
        for (String label : List.of("base", "updated")) {
            var selected = label.equals("base") ? base : documents;
            String manifest = "generation-" + label + ".json", expected = "expected-" + label + ".json";
            json(output.resolve(manifest), Corpus.manifest(selected, corpusHash)); String generation = sha(output.resolve(manifest));
            var oracle = new Oracle(selected, work.resolve(generation + ".db"));
            oracle.crossCheckSql(queryData.getAsJsonArray("queries"), work.resolve(generation + ".db"));
            json(output.resolve(expected), oracle.expected(queryData.getAsJsonArray("queries"), generation, queryHash));
            descriptors.add(object("manifest", manifest, "generation_id", generation, "parent_generation_id", parent, "expected", expected));
            parent = generation;
        }
        // Completion marker is written only after both generations pass the SQL check.
        for (var document : documents) require(sha(inside(output, document.rawPath())).equals(document.revision()), "Output source changed during preparation");
        json(output.resolve("bundle.json"), object("schema_version", 1, "corpus_manifest", "corpus-manifest.csv", "queries", "queries.json",
                "query_set_sha256", queryHash, "generations", descriptors));
        return object("status", "passed", "validation", "generated-and-cross-checked-with-sql", "base_books", bases, "added_books", additions,
                "queries", queryCount, "corpus_manifest_sha256", corpusHash, "query_set_sha256", queryHash);
    }
}
