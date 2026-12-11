package com.inverseek.reference;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceTest {
    @TempDir Path temp;
    Path fixtures() { return Path.of(System.getProperty("reference.fixtures")).toAbsolutePath(); }

    @Test void handDerivedCasesMatchJavaParserIndependentOracleAndSql() throws Exception {
        JsonObject result = Main.verify(fixtures(), temp.resolve("verify"));
        assertEquals(24, result.get("query_cases_checked").getAsInt());
        assertEquals("passed", result.get("status").getAsString());
    }

    @Test void canonicalGenerationBytesMatchCommittedFixture() throws Exception {
        var corpus = Corpus.load(fixtures(), "corpus-manifest.csv");
        var manifest = Artifacts.read(fixtures().resolve("generation-base.json"));
        var books = Corpus.generation(manifest, corpus);
        assertArrayEquals(Files.readAllBytes(fixtures().resolve("generation-base.json")),
                Artifacts.canonical(Corpus.manifest(books, corpus.manifestHash())));
    }

    @Test void csvRoundTripsQuotesCommasUnicodeAndNewlines() {
        var rows = List.of(List.of("id", "author", "title"), List.of("11", "Élise, Example", "\"Quoted\"\nTitle"), List.of("12", "", ""));
        assertEquals(rows, Csv.parse(Csv.encode(rows)));
        assertThrows(IllegalArgumentException.class, () -> Csv.parse("id\n\"unclosed"));
        assertThrows(IllegalArgumentException.class, () -> Csv.parse("id\n\"closed\"extra"));
    }

    @Test void changedRawBytesAreRejected() throws Exception {
        Path copy = copyFixture(); Path raw = copy.resolve("raw/9000001-base.txt");
        Files.writeString(raw, Files.readString(raw) + "changed\n", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> Main.verify(copy, temp.resolve("work")));
    }

    @Test void bodyChecksumIsRecomputedByJavaNotJustComparedBetweenManifests() throws Exception {
        Path copy = copyFixture(); Path manifest = copy.resolve("corpus-manifest.csv");
        String text = Files.readString(manifest); var rows = Csv.parse(text);
        var changed = new ArrayList<>(rows.get(1)); changed.set(6, "0".repeat(64));
        var all = new ArrayList<>(rows); all.set(1, changed); Files.writeString(manifest, Csv.encode(all));
        var error = assertThrows(IllegalArgumentException.class, () -> Corpus.load(copy, "corpus-manifest.csv"));
        assertTrue(error.getMessage().contains("Java body checksum"));
    }

    @Test void plausibleButWrongExpectedScoreIsRejected() throws Exception {
        Path copy = copyFixture(); Path expected = copy.resolve("expected-base.json");
        var value = Artifacts.read(expected);
        value.getAsJsonArray("cases").get(0).getAsJsonObject().getAsJsonArray("all_results")
                .get(0).getAsJsonObject().addProperty("score", 123.0);
        Files.write(expected, Artifacts.canonical(value));
        var error = assertThrows(IllegalArgumentException.class, () -> Main.verify(copy, temp.resolve("work")));
        assertTrue(error.getMessage().contains("Score mismatch"));
    }

    @Test void unsafePathsAndDuplicateJsonMembersAreRejected() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> Artifacts.inside(fixtures(), "../outside.txt"));
        Path bad = temp.resolve("bad.json"); Files.writeString(bad, "{\"x\":1,\"x\":2}");
        assertThrows(IllegalArgumentException.class, () -> Artifacts.read(bad));
    }

    @Test void unicodeTokenizationRemainsTheSameInBothImportedServices() {
        for (String value : List.of("e\u0301lan café mañana", "İSTANBUL foo_bar abc123", "amber AMBER, river"))
            assertEquals(com.inverseek.indexing.Tokenizer.tokenize(value), com.inverseek.search.Tokenizer.tokenize(value));
    }

    @Test void prepareProducesTwoVerifiableDeterministicGenerationsAnd200Queries() throws Exception {
        Path source = createSource();
        var first = Main.prepare(source, source.resolve("selection.csv"), temp.resolve("bundle-one"), temp.resolve("work-one"), 3, 1, 200);
        assertEquals(200, first.get("queries").getAsInt());
        Main.verify(temp.resolve("bundle-one"), temp.resolve("verify-one"));
        Main.prepare(source, source.resolve("selection.csv"), temp.resolve("bundle-two"), temp.resolve("work-two"), 3, 1, 200);
        for (String file : List.of("corpus-manifest.csv", "queries.json", "generation-base.json", "generation-updated.json", "expected-base.json", "expected-updated.json", "bundle.json"))
            assertArrayEquals(Files.readAllBytes(temp.resolve("bundle-one").resolve(file)), Files.readAllBytes(temp.resolve("bundle-two").resolve(file)), file);
    }

    @Test void wrongSelectionCountCannotPublishCompletionMarker() throws Exception {
        Path source = createSource(); Path output = temp.resolve("incomplete");
        assertThrows(IllegalArgumentException.class, () -> Main.prepare(source, source.resolve("selection.csv"), output, temp.resolve("work"), 1000, 200, 200));
        assertFalse(Files.exists(output.resolve("bundle.json")));
    }

    @Test void frequencyBandsMeasureDocumentPresenceRatherThanVocabularyPositions() {
        var books = new ArrayList<Corpus.Document>();
        for (int i = 0; i < 100; i++) {
            Map<String,Integer> frequencies = new TreeMap<>();
            frequencies.put("amber", 1); frequencies.put("lantern", 1);
            frequencies.put("rare" + (char) ('a' + i / 26) + (char) ('a' + i % 26), 1);
            if (i < 10) frequencies.put("middle", 2);
            books.add(new Corpus.Document(i + 1, "0".repeat(64), "base", "https://example.invalid/", "raw/fixture.txt", "0".repeat(64),
                    new com.inverseek.indexing.HeaderParser.BookMetadata("Fixture", "Author", "en"), frequencies));
        }
        var generated = new Oracle(books, temp.resolve("config.db")).generateQueries(200);
        assertTrue(generated.getAsJsonObject("frequency_bands").getAsJsonArray("fallback_used").isEmpty());
        for (var element : generated.getAsJsonArray("queries")) {
            var query = element.getAsJsonObject(); String category = query.get("category").getAsString();
            if (!Set.of("rare-band", "middle-band", "frequent-band").contains(category)) continue;
            String term = query.get("q").getAsString();
            long presence = books.stream().filter(b -> b.frequencies().containsKey(term)).count();
            if (category.equals("rare-band")) assertTrue(presence <= 1);
            if (category.equals("middle-band")) assertTrue(presence >= 5 && presence < 50);
            if (category.equals("frequent-band")) assertTrue(presence >= 50);
        }
    }

    private Path createSource() throws Exception {
        Path root = temp.resolve("source"); Files.createDirectories(root.resolve("raw"));
        var selection = new ArrayList<List<String>>(); selection.add(List.of("book_id", "split", "source_url", "raw_path"));
        for (int id = 11; id <= 14; id++) {
            String body = id % 2 == 0 ? "amber river lantern meadow" : "amber river river lantern forest";
            String raw = "Title: Book " + id + "\nAuthor: Example Author\nLanguage: English\n\n*** START OF THE PROJECT GUTENBERG EBOOK FIXTURE ***\n\n"
                    + body + "\n\n*** END OF THE PROJECT GUTENBERG EBOOK FIXTURE ***\n";
            Files.writeString(root.resolve("raw/" + id + ".txt"), raw, StandardCharsets.UTF_8);
            selection.add(List.of(Integer.toString(id), id == 14 ? "addition" : "base", "https://example.invalid/" + id, "raw/" + id + ".txt"));
        }
        Files.writeString(root.resolve("selection.csv"), Csv.encode(selection), StandardCharsets.UTF_8);
        return root;
    }

    private Path copyFixture() throws Exception {
        Path root = temp.resolve("copy");
        try (var files = Files.walk(fixtures())) {
            for (Path path : files.toList()) {
                Path target = root.resolve(fixtures().relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(target); else Files.copy(path, target);
            }
        }
        return root;
    }
}
