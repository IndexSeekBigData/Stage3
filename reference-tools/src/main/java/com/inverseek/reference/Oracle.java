package com.inverseek.reference;

import com.google.gson.*;
import com.inverseek.indexing.DatamartStore;
import com.inverseek.indexing.HeaderParser;
import com.inverseek.search.*;
import java.nio.file.*;
import java.util.*;
import static com.inverseek.reference.Artifacts.*;

/** An independent in-memory scorer cross-checked against the imported SQL search. */
final class Oracle {
    record Hit(int book_id, double score, String title, String author, String language, Integer year) {}
    private final List<Corpus.Document> books;
    private final Map<String,Integer> df = new TreeMap<>();
    private final QueryParser parser;

    Oracle(List<Corpus.Document> books, Path database) {
        this.books = List.copyOf(books);
        parser = new QueryParser(config(database));
        for (var book : books) for (String term : book.frequencies().keySet()) df.merge(term, 1, Integer::sum);
    }

    static com.inverseek.search.Config config(Path database) {
        return new com.inverseek.search.Config(0, database, 20, 100, List.of("*"), 5000, 0);
    }

    SearchQuery parse(JsonObject query) {
        Map<String,List<String>> values = new LinkedHashMap<>();
        values.put("q", List.of(query.get("q").getAsString()));
        for (String key : List.of("offset", "limit")) values.put(key, List.of(query.get(key).getAsString()));
        for (var field : query.getAsJsonObject("filters").entrySet()) {
            require(Set.of("author", "language", "year").contains(field.getKey()), "Unknown query filter");
            values.put(field.getKey(), List.of(field.getValue().getAsString()));
        }
        return parser.parse(values);
    }

    List<Hit> search(SearchQuery query) {
        List<Hit> result = new ArrayList<>();
        for (var book : books) {
            if (!book.frequencies().keySet().containsAll(query.terms())) continue;
            var metadata = book.metadata();
            String normalizedAuthor = HeaderParser.normalizeAuthor(metadata.author());
            if (query.authorNorm() != null && (normalizedAuthor == null || !normalizedAuthor.contains(query.authorNorm()))) continue;
            if (query.language() != null && !query.language().equals(metadata.language())) continue;
            if (query.year() != null) continue; // This corpus has no original publication year.
            double score = 0;
            for (String term : query.terms()) score += book.frequencies().get(term) * Math.log1p((double) books.size() / df.get(term));
            result.add(new Hit(book.id(), score, metadata.title(), metadata.author(), metadata.language(), null));
        }
        result.sort(Comparator.comparingDouble(Hit::score).reversed().thenComparingInt(Hit::book_id));
        return List.copyOf(result);
    }

    static boolean sameScore(double actual, double expected) {
        return Double.isFinite(actual) && Double.isFinite(expected)
                && Math.abs(actual - expected) <= 1e-12 + 1e-9 * Math.max(Math.abs(actual), Math.abs(expected));
    }

    static void compare(JsonArray expected, List<Hit> actual, String context) {
        require(expected.size() == actual.size(), "Membership length mismatch: " + context);
        for (int i = 0; i < actual.size(); i++) {
            JsonObject hit = expected.get(i).getAsJsonObject(); Hit value = actual.get(i);
            require(hit.get("book_id").getAsInt() == value.book_id(), "Ordered book mismatch: " + context + " at " + i);
            require(sameScore(hit.get("score").getAsDouble(), value.score()), "Score mismatch: " + context);
            for (String key : List.of("title", "author", "language", "year")) if (hit.has(key)) {
                require(hit.get(key).equals(JSON.toJsonTree(value).getAsJsonObject().get(key)), "Metadata mismatch: " + context);
            }
        }
    }

    static List<Hit> page(List<Hit> all, int offset, int limit) {
        int start = Math.min(offset, all.size());
        return all.subList(start, (int) Math.min((long) start + limit, all.size()));
    }

    private static Hit hit(IndexReader.Result row) {
        return new Hit(row.book_id(), row.score(), row.title(), row.author(), row.language(), row.year());
    }

    void crossCheckSql(JsonArray queries, Path database) throws Exception {
        require(!Files.exists(database), "Use a fresh SQL work directory: " + database);
        var store = new DatamartStore(database);
        store.rebuildIndex(books.stream().map(b -> new DatamartStore.BookData(Integer.toString(b.id()), b.metadata(),
                Path.of(b.rawPath()), b.frequencies(), b.bodySha())).toList());
        var service = new SearchService(new IndexReader(config(database)));
        for (var element : queries) {
            var specification = element.getAsJsonObject(); SearchQuery query = parse(specification);
            List<Hit> expected = search(query);
            var response = service.search(query);
            require(response.total() == expected.size(), "SQL total mismatch: " + query.query());
            compare(JSON.toJsonTree(page(expected, query.offset(), query.limit())).getAsJsonArray(),
                    response.results().stream().map(Oracle::hit).toList(), "SQL requested page");
            // Walk every page, including queries whose configured offset is past the end.
            for (int offset = 0; offset < expected.size(); offset += 100) {
                var paged = new SearchQuery(query.query(), query.terms(), query.author(), query.authorNorm(), query.language(), query.year(), offset, 100);
                var actual = service.search(paged);
                require(actual.total() == expected.size(), "SQL total changed across pages");
                compare(JSON.toJsonTree(page(expected, offset, 100)).getAsJsonArray(),
                        actual.results().stream().map(Oracle::hit).toList(), "SQL full pagination");
            }
        }
    }

    JsonObject expected(JsonArray queries, String generationId, String queryHash) {
        List<JsonObject> cases = new ArrayList<>();
        for (var element : queries) {
            var specification = element.getAsJsonObject(); SearchQuery query = parse(specification);
            var all = search(query);
            cases.add(object("query_id", specification.get("query_id").getAsString(), "total", all.size(),
                    "all_results", all, "page", page(all, query.offset(), query.limit())));
        }
        return object("schema_version", 1, "contract_id", CONTRACT, "generation_id", generationId,
                "query_set_sha256", queryHash, "origin", "independent-java-scorer-cross-checked-with-sql", "cases", cases);
    }

    void verifyExpected(JsonArray queries, JsonObject expected, String generationId, String queryHash) {
        contract(expected);
        require(expected.get("generation_id").getAsString().equals(generationId), "Expected generation mismatch");
        require(expected.get("query_set_sha256").getAsString().equals(queryHash), "Expected query hash mismatch");
        Map<String,JsonObject> byId = new LinkedHashMap<>();
        for (var element : expected.getAsJsonArray("cases")) {
            var entry = element.getAsJsonObject();
            require(byId.put(entry.get("query_id").getAsString(), entry) == null, "Duplicate expected query ID");
        }
        require(byId.size() == queries.size(), "Expected query count mismatch");
        for (var element : queries) {
            var specification = element.getAsJsonObject(); SearchQuery query = parse(specification);
            String id = specification.get("query_id").getAsString(); var reference = byId.remove(id);
            require(reference != null, "Missing expected query: " + id);
            var all = search(query);
            require(reference.get("total").getAsInt() == all.size(), "Oracle total mismatch: " + id);
            compare(reference.getAsJsonArray("all_results"), all, id);
            compare(reference.getAsJsonArray("page"), page(all, query.offset(), query.limit()), id + " page");
        }
    }

    JsonObject generateQueries(int count) {
        require(count >= 10 && count <= 1000, "Query count must be between 10 and 1000");
        List<String> byFrequency = df.keySet().stream().filter(t -> t.length() <= 24)
                .sorted(Comparator.comparingInt((String t) -> df.get(t)).thenComparing(t -> t)).toList();
        require(!byFrequency.isEmpty(), "Cannot generate queries from an empty vocabulary");
        int frequentMin = (books.size() + 1) / 2;
        int middleMin = Math.max(1, (books.size() + 19) / 20);
        int rareMax = Math.max(1, books.size() / 100);
        List<String> frequent = byFrequency.stream().filter(t -> df.get(t) >= frequentMin)
                .sorted(Comparator.comparingInt((String t) -> df.get(t)).reversed().thenComparing(t -> t)).toList();
        List<String> middle = byFrequency.stream().filter(t -> df.get(t) >= middleMin && df.get(t) < frequentMin)
                .sorted(Comparator.comparingDouble((String t) -> Math.abs(df.get(t) - books.size() * .1)).thenComparing(t -> t)).toList();
        List<String> rare = byFrequency.stream().filter(t -> df.get(t) <= rareMax).toList();
        List<String> fallback = new ArrayList<>();
        if (frequent.isEmpty()) {
            fallback.add("frequent");
            frequent = byFrequency.stream().sorted(Comparator.comparingInt((String t) -> df.get(t)).reversed().thenComparing(t -> t)).toList();
        }
        if (middle.isEmpty()) { fallback.add("middle"); middle = byFrequency; }
        if (rare.isEmpty()) { fallback.add("rare"); rare = byFrequency; }
        JsonArray queries = new JsonArray();
        for (int i = 0; i < count; i++) {
            int band = i % 3;
            List<String> pool = switch (band) { case 0 -> rare; case 1 -> middle; default -> frequent; };
            int smallCorpusOffset = band == 1 && books.size() < 20 ? pool.size() / 2 : 0;
            String term = pool.get((i / 10 + smallCorpusOffset) % pool.size());
            int group = i / 10, groups = (count + 9) / 10;
            // Spread document-dependent queries across the whole base corpus,
            // rather than sampling only its first twenty books.
            var document = books.get(Math.min(books.size() - 1, group * books.size() / groups));
            List<String> localTerms = document.frequencies().keySet().stream().filter(t -> t.length() <= 24)
                    .sorted(Comparator.comparingInt((String t) -> document.frequencies().get(t)).reversed().thenComparing(t -> t)).toList();
            int localStart = Math.min(Math.max(0, localTerms.size() - 3), group * localTerms.size() / groups);
            String text = term, category = switch (band) { case 0 -> "rare-band"; case 1 -> "middle-band"; default -> "frequent-band"; };
            JsonObject filters = new JsonObject(); int offset = 0, limit = 10;
            switch (i % 10) {
                case 3, 4 -> {
                    int terms = i % 10 == 3 ? 2 : 3;
                    if (localTerms.size() >= terms) text = String.join(" ", localTerms.subList(localStart, localStart + terms));
                    category = "and-" + terms;
                }
                case 5 -> {
                    if (document.metadata().author() != null && !localTerms.isEmpty()) {
                        String author = document.metadata().author();
                        filters.addProperty("author", author.substring(0, Math.min(64, author.length())));
                        text = localTerms.get(localStart); category = "author-filter";
                    }
                }
                case 6 -> { filters.addProperty("language", "en"); category = "language-filter"; }
                case 7 -> {
                    text = "inverseekabsent" + letters(i);
                    while (df.containsKey(text)) text += "z";
                    category = "empty-membership";
                }
                case 8 -> { offset = 3; limit = 3; category = "pagination"; }
                case 9 -> { text = term + " " + term; category = "repeated-term"; }
                default -> { }
            }
            queries.add(object("query_id", String.format(Locale.ROOT, "q%03d", i + 1), "q", text, "filters", filters,
                    "offset", offset, "limit", limit, "category", category));
        }
        return object("schema_version", 1, "contract_id", CONTRACT, "queries", queries,
                "frequency_bands", object("base_books", books.size(), "frequent_min_df", frequentMin,
                        "middle_min_df", middleMin, "middle_max_df", frequentMin - 1,
                        "rare_max_df", rareMax, "fallback_used", fallback));
    }

    private static String letters(int number) {
        StringBuilder text = new StringBuilder();
        do { text.append((char) ('a' + number % 26)); number /= 26; } while (number > 0);
        return text.toString();
    }
}
