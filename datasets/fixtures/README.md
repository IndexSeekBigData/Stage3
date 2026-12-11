# Synthetic reference bundle

These are original tiny texts for deterministic functional cases. They are not Gutenberg downloads and do not count toward the real corpus. IDs 9,000,001, 9,000,002 and 9,000,010 are reserved for these fixtures.

Base documents have bodies `amber river river lantern`, `amber river lantern` and `amber meadow lantern`. A replacement of 9,000,001 has `amber forest lantern`: the new generation must remove that book's `river` posting while the old generation remains unchanged. The third book has language `fr` to exercise exact language filters; the others use `en`.

`generation-base.json` and `generation-updated.json` use the same corpus manifest but select different revisions for one ID. `bundle.json` hashes their exact bytes and separately records their relationship and expected-result files. Generation ID is not a counter.

`queries.json` includes AND, repeated terms, exact score ties with numeric ID ordering, pagination, author accent normalization, language, unknown terms and null-year behavior. Expectations are hand-derived using N=3, with df calculated across the whole selected generation before filters. They are illustrative smoke cases, not the 200-query production oracle.

Validate from the repository root:

```powershell
python tools/reference/verify_bundle.py datasets/fixtures
```

No input files are downloaded or rewritten. The [Java reference tool](../../reference-tools/README.md) recomputes body hashes and metadata, checks the hand-derived expectations with an independent scorer, and cross-checks every result page against SQLite.
