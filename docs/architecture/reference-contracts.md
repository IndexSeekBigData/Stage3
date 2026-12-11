# Search, document and generation contracts

Contract identifier: `inverseek-search-v1`. These are requirements for the upcoming distributed implementation; the inherited services are a reference, not an implementation of distributed publication.

## Document identity

`book_id` is an integer from 1 to 10,000,000. A document revision is the lowercase SHA-256 of its exact UTF-8 raw source bytes. `body_sha256` hashes the exact UTF-8 output of the Java BookParser body, including its terminating newline. Keep the two hashes separate: a metadata change can change the raw revision without changing the body.

Corpus paths are relative POSIX-style paths inside the mirror bundle. Do not put absolute paths, `..`, credentials or machine-specific locations in a logical manifest. A generation contains one revision per book ID. Replacing a revision replaces its metadata and all postings; removed terms must disappear. Retry idempotency is scoped to `(book_id, revision)`, not book ID alone.

The acquisition manifest describes reproducible input, not a replicated-storage acknowledgment. The later storage protocol adds holders, checksums, attempt/owner and confirmation state. Never treat a manifest row alone as evidence that RF=2 has been satisfied.

## Parsing and query semantics

The pinned Java BookParser removes a leading BOM, converts CRLF to LF and separates header/body at Gutenberg markers. It strips boundary whitespace and adds a final LF. Index only the body. Preserve this exact behavior; version the contract if it changes.

The pinned Java tokenizer lowercases using Locale.ROOT and matches `\b[a-zA-Z]{3,}\b`. Term frequency is the number of occurrences; there is no stemming or stop-word list. Do not approximate these Unicode/boundary semantics with another language's regex for the production oracle.

Queries require 1-10 distinct indexed terms, sorted lexically, and use AND membership. Repeated query terms do not boost score. Preserve the existing parser's input limits, error codes, blank handling and repeated-parameter validation. Author matching is a literal substring after NFD accent removal and Locale.ROOT lowercasing; SQL wildcard characters must remain literal. Language is the normalized ISO code and matches exactly. `year` remains null for the real corpus; performance queries omit year, while functional cases check empty matches and invalid values.

For generation G, `N` is the number of books, including books without postings. `df(t)` counts all books containing t in G before query filters. A missing term gives no matches. Use:

```text
idf(t) = ln(1 + N / df(t))
score(book, query) = sum(tf(book, t) * idf(t))
```

Use double precision and deterministic ascending-term accumulation in the new backends. Sort by descending score, then ascending numeric book ID. Filter before pagination; `total` is the complete filtered membership, independent of offset/limit. Preserve null metadata and the API's metadata normalization.

Score acceptance: `abs(actual - expected) <= 1e-12 + 1e-9 * max(abs(actual), abs(expected))`. This tolerance does not permit missing books, different ordering or another generation. Record near-tie numerical differences when checking the inherited SQL baseline; do not silently change ranking to make a benchmark pass.

## Immutable generations

The input manifest fixes schema version, contract ID, corpus-manifest byte checksum, and a numerically sorted set of `(book_id, revision, body_sha256)` entries. It contains no backend-specific paths, timestamps, owners or host identities. Its SHA-256 is its `generation_id`; equivalent A/B runs use the same exact manifest bytes. Parent linkage and publication events live in separate records so rollback can refer to an existing generation unchanged.

Use an ordered, reproducible serialization for generated manifests: UTF-8, no BOM, LF endings, JSON object keys sorted, compact separators and one trailing LF. Hash the stored bytes; never reserialize before verifying their hash. Reject duplicate books, unknown revisions or different contract identifiers.

Publisher preparation, readiness and activation are different states. Preparing C must not mutate G*. A query pins one generation for postings, N/df, metadata and results. B uses a separate map namespace per generation and publisher attempt; a new publisher does not reuse incomplete maps written by an old owner. A opens separate immutable snapshot readers. No worker may mutate a sealed, published generation.

Publication verifies the current owner/session and expected coordinator state. Immutable outputs from expired attempts cannot become visible and can be collected later. Keep logical identity, physical artifact hash and ownership token separate. The later publication record references the logical manifest, backend artifact, parent publication and authority check.

## Serving and observability

Readiness is generation-specific. Prepare at least two Search instances on distinct hosts before activation. A backend unable to serve a requested generation fails with 503; it must not return partial results or silently fall back. The gateway supplies the required generation and responses identify request, backend and generation.

Consul publication and gateway reload are not atomic together. Record publication time, effective upstream time and returned generations. Old-generation responses are stale relative to a newly committed target; distinguish pre-transition in-flight queries. Retain old readers/maps until pinned queries finish. Measure transition behavior instead of assuming instantaneous visibility.

Store corpus hash, generation ID, query-set hash, commit, physical hosts, process/member identities, thread pools, workload and actual timestamps in every later run manifest. Cohorts must not silently shrink when a backend fails. Track confirmed documents externally for freshness and integrity reconciliation.
