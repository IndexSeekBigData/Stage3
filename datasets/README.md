# Corpus and logical reference artifacts

The [full reference](frozen/full/README.md) contains the validated selection of 1,000 English base books and 200 additions, with 200 distinct queries and full expected results for both generations. `fixtures/` is a synthetic format/integrity bundle only. It is excluded from production book counts and performance claims.

## Corpus manifest v1

UTF-8 CSV without BOM, LF line endings, standard CSV quoting, exact header:

```text
book_id,revision,split,source_url,raw_path,raw_sha256,body_sha256,title,author,language,year
```

Rows are ordered by numeric book ID then revision; `(book_id, revision)` is unique. `revision` equals the lowercase raw-byte SHA-256. `split` is `base`, `addition` or `replacement`; synthetic replacements are separate functional fixtures. Paths are relative to the bundle and use `/`. Empty metadata cells represent null; year is empty for this corpus. Language is `en` in production and may differ in controlled filter fixtures.

The acquisition tool must preserve raw bytes, verify UTF-8, validate Java parsing/metadata, record actual source URLs and reject incomplete/invalid documents. Use SHA-256 of the exact Java parser body for `body_sha256`. Keep downloaded bodies under ignored `data/`, not in Git. Small synthetic raw inputs are checked in.

`corpus-manifest.csv` and its byte checksum freeze selection, content and metadata for a campaign. The later document store records RF=2 confirmations separately. No automatic substitution of missing books during paired runs.

## Generation manifest v1

An immutable JSON manifest contains `schema_version`, `contract_id`, `corpus_manifest_sha256`, and `books` ordered by numeric ID. Each book has `book_id`, `revision`, `body_sha256`. Exactly one revision per ID. The SHA-256 of the manifest file bytes is the logical `generation_id`. This identity is shared by A/B and is distinct from SQLite's local version counter or a publisher attempt token.

Use sorted JSON keys, compact separators, LF and one final newline when generating the file. Verify its stored bytes before loading. Parent/publication/physical placement data are separate records so backend artifacts and rollback do not change logical identity.

## Queries and expected results

The [Java reference tools](../reference-tools/README.md) generate queries and independently score them, then cross-check the full results against SQLite. The full-corpus run is recorded under frozen/full/. Freeze 200 queries independently of A/B; include frequency bands, AND, repeated terms, empty matches, author/language filters, ties and later pages. Validate invalid parameters separately from timed valid-query load.

Each query has stable `query_id`, query text, optional filters and explicit offset/limit. Each generation's expected output stores generation ID, query-set checksum, full ordered IDs and scores, total and requested page. Top-10 alone cannot validate pagination or complete membership.

See [reference contracts](../docs/architecture/reference-contracts.md) for scoring, canonical identities, readiness and numerical tolerance. The small fixture expectations are hand-derived smoke cases, not certification of a production oracle. The bundle verifier checks hashes, relationships and expected-output structure; it does not replace Java tokenization/ranking validation.

## Reference preservation

Retain the verified portable archive and use the accepted manifests/oracle evidence under frozen/full/ when preparing the local mirror. A new input reference requires another complete validation. Record accepted and rejected books, selected IDs, commands and actual validation results before declaring the reference gate complete. Never download the 1,200 books afresh in a benchmark run.
