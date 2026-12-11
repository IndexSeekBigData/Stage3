package com.inverseek.reference;

import com.google.gson.*;
import com.inverseek.ingestion.BookParser;
import com.inverseek.indexing.HeaderParser;
import com.inverseek.indexing.Tokenizer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static com.inverseek.reference.Artifacts.*;

final class Corpus {
    static final List<String> HEADER = List.of("book_id", "revision", "split", "source_url", "raw_path", "raw_sha256",
            "body_sha256", "title", "author", "language", "year");
    record Document(int id, String revision, String split, String source, String rawPath, String bodySha,
                    HeaderParser.BookMetadata metadata, Map<String,Integer> frequencies) {}
    record Loaded(String manifestHash, Map<String,Document> revisions) {}
    private Corpus() {}
    static String key(int id, String revision) { return id + ":" + revision; }

    static int id(String value) {
        require(value.matches("[1-9][0-9]{0,7}"), "Invalid canonical book ID");
        int id = Integer.parseInt(value); require(id <= 10_000_000, "Book ID outside supported range"); return id;
    }

    static Document parse(Path root, int id, String split, String source, String relative) throws IOException {
        Path path = inside(root, relative);
        require(Files.size(path) <= 32L * 1024 * 1024, "Book exceeds reference byte limit");
        byte[] raw = Files.readAllBytes(path);
        String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString();
        var book = BookParser.split(id, text);
        var metadata = HeaderParser.parseContent(book.header());
        return new Document(id, sha(raw), split, source, relative,
                sha(book.body().getBytes(StandardCharsets.UTF_8)), metadata,
                Collections.unmodifiableMap(new TreeMap<>(Tokenizer.tokenize(book.body()))));
    }

    static Loaded load(Path root, String manifest) throws IOException {
        Path file = inside(root, manifest);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        require(!text.contains("\r"), "Corpus CSV must use LF");
        var rows = Csv.parse(text);
        require(!rows.isEmpty() && rows.get(0).equals(HEADER), "Incorrect corpus header");
        Map<String,Document> documents = new LinkedHashMap<>();
        int previousId = 0; String previousRevision = "";
        for (var row : rows.subList(1, rows.size())) {
            require(row.size() == HEADER.size(), "Malformed corpus row");
            int bookId = id(row.get(0)); String revision = row.get(1);
            require(bookId > previousId || (bookId == previousId && revision.compareTo(previousRevision) > 0), "Unsorted/duplicate corpus revision");
            require(Set.of("base", "addition", "replacement").contains(row.get(2)), "Invalid split");
            require(row.get(10).isEmpty(), "Corpus year must be null");
            var book = parse(root, bookId, row.get(2), row.get(3), row.get(4));
            require(book.revision().equals(revision) && revision.equals(row.get(5)), "Raw checksum mismatch for " + bookId);
            require(book.bodySha().equals(row.get(6)), "Java body checksum mismatch for " + bookId);
            require(Objects.equals(book.metadata().title(), nullable(row.get(7))) && Objects.equals(book.metadata().author(), nullable(row.get(8)))
                    && Objects.equals(book.metadata().language(), nullable(row.get(9))), "Java metadata mismatch for " + bookId);
            documents.put(key(bookId, revision), book);
            previousId = bookId; previousRevision = revision;
        }
        require(!documents.isEmpty(), "Empty corpus");
        return new Loaded(sha(file), Collections.unmodifiableMap(documents));
    }

    static List<Document> generation(JsonObject manifest, Loaded corpus) {
        contract(manifest);
        require(manifest.get("corpus_manifest_sha256").getAsString().equals(corpus.manifestHash()), "Corpus manifest digest mismatch");
        List<Document> selected = new ArrayList<>(); int previous = 0;
        for (var element : manifest.getAsJsonArray("books")) {
            var entry = element.getAsJsonObject(); int id = id(entry.get("book_id").getAsString());
            require(id > previous, "Generation IDs must be strictly increasing");
            var book = corpus.revisions().get(key(id, entry.get("revision").getAsString()));
            require(book != null, "Unknown document revision");
            require(book.bodySha().equals(entry.get("body_sha256").getAsString()), "Generation body hash mismatch");
            selected.add(book); previous = id;
        }
        require(!selected.isEmpty(), "Empty generation"); return List.copyOf(selected);
    }

    static JsonObject manifest(List<Document> documents, String corpusHash) {
        List<JsonObject> books = documents.stream().sorted(Comparator.comparingInt(Document::id))
                .map(d -> object("book_id", d.id(), "revision", d.revision(), "body_sha256", d.bodySha())).toList();
        return object("schema_version", 1, "contract_id", CONTRACT, "corpus_manifest_sha256", corpusHash, "books", books);
    }

    static String nullable(String value) { return value.isEmpty() ? null : value; }
    static String cell(String value) { return value == null ? "" : value; }

    static List<Document> importSelection(Path source, Path selection, Path output, int baseCount, int updateCount) throws IOException {
        var rows = Csv.parse(Files.readString(selection, StandardCharsets.UTF_8));
        require(!rows.isEmpty() && rows.get(0).equals(List.of("book_id", "split", "source_url", "raw_path")), "Incorrect selection header");
        List<Document> books = new ArrayList<>(); Set<Integer> ids = new HashSet<>();
        int bases = 0, updates = 0;
        for (var row : rows.subList(1, rows.size())) {
            require(row.size() == 4, "Malformed selection row");
            int bookId = id(row.get(0)); require(bookId < 9_000_000 && ids.add(bookId), "Reserved or duplicate production ID");
            String split = row.get(1); require(split.equals("base") || split.equals("addition"), "Invalid production split");
            var parsed = parse(source, bookId, split, row.get(2), row.get(3));
            require("en".equals(parsed.metadata().language()), "Non-English/missing language for selected book " + bookId);
            require(row.get(2).startsWith("https://") || row.get(2).startsWith("http://"), "Production source URL required");
            String relative = "raw/" + bookId + ".txt";
            byte[] copied = Files.readAllBytes(inside(source, row.get(3)));
            require(sha(copied).equals(parsed.revision()), "Source changed while preparing " + bookId);
            exact(output.resolve(relative), copied);
            books.add(new Document(parsed.id(), parsed.revision(), split, parsed.source(), relative,
                    parsed.bodySha(), parsed.metadata(), parsed.frequencies()));
            if (split.equals("base")) bases++; else updates++;
        }
        require(bases == baseCount && updates == updateCount, "Selection count mismatch: base=" + bases + " addition=" + updates);
        books.sort(Comparator.comparingInt(Document::id));
        List<List<String>> manifest = new ArrayList<>(); manifest.add(HEADER);
        for (var d : books) manifest.add(List.of(Integer.toString(d.id()), d.revision(), d.split(), d.source(), d.rawPath(),
                d.revision(), d.bodySha(), cell(d.metadata().title()), cell(d.metadata().author()), cell(d.metadata().language()), ""));
        exact(output.resolve("corpus-manifest.csv"), Csv.encode(manifest).getBytes(StandardCharsets.UTF_8));
        return List.copyOf(books);
    }
}
