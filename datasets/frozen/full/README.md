# Frozen corpus and oracle

Reference accepted at 2026-12-12T17:31:24.145026+00:00.

- Base: **1,000 English books**.
- Updated generation: **1,200 books**, adding 200 new IDs.
- Query set: **200 distinct request specifications**, identical in both generations.
- Java parsing/body checksums and independent scoring were cross-checked against SQLite, including all result pages.
- Same-ID replacement, removed-term and exact-tie cases remain covered separately by the committed synthetic fixtures.

This closes the corpus/oracle reference work. It does not certify distributed storage, discovery, failure tolerance or comparative performance. Hardware inventory and the three-/two-computer deployment profiles still require laboratory validation.

## Identities and evidence

Corpus manifest SHA-256: `d9a57d2150a27fe76ff5ed3a03c721bc6e73c12adede725e98f25447e663cd4e`.

Query set SHA-256: `48cce4378bb33947bf3c43c665fb2a3243b376b7331da36085f90b08c80c29f3`.

`reference.json` lists generation IDs, every stored/uncompressed file hash and archive identity. `java-preparation-report.json` records the successful full Java preparation. `execution-provenance.json` identifies the tested code state and actual source selection; `source-selection.csv` is the accepted source list.

`corpus-statistics.json` records actual book, word-occurrence, posting and vocabulary counts plus query-category counts. `query-frequency-evidence.csv` independently checks the generated single-term bands against document frequencies in the base SQLite snapshot. These are input properties and correctness evidence, not benchmark measurements.

Large expected-result JSON files are gzip-compressed here when useful. `reference.json` maps their original names to stored names and hashes. These are metadata/oracle evidence, not a directly runnable bundle: the raw books intentionally remain outside Git.

## Restore the exact input on the laboratory mirror host

The verified portable archive is `inverseek-reference-full.zip` (215570652 bytes), generated locally under `data/exports/`. Retain/share that archive with the team; it is not published by this repository. It includes all exact raw inputs, canonical manifests, queries and full oracles. It contains no work databases or IDE data.

```powershell
$archive = 'data/exports/inverseek-reference-full.zip'
$expected = (Get-Content datasets/frozen/full/reference.json -Raw | ConvertFrom-Json).portable_archive.sha256
$actual = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()
if ($actual -ne $expected) { throw 'Reference archive checksum mismatch' }
# Use a new, empty destination; do not overwrite another reference.
Expand-Archive -LiteralPath $archive -DestinationPath data/reference/restored
python tools/reference/verify_bundle.py data/reference/restored
python tools/reference/serve_mirror.py --bundle data/reference/restored --bind <lab-IP> --port 8090
```

The mirror's book routes are compatible with the inherited ingestion service. Set `GUTENBERG_BASE_URL` to that mirror. This is setup of the input source; workers must still fetch documents automatically and the replicated store remains future work.

If the archive is unavailable, the source list and raw/body checksums describe exactly what must be reacquired. A newly generated catalog or edited Gutenberg file is not an interchangeable replacement for this frozen input. A failed hash is a failure, not permission to silently use a different book. To intentionally change the corpus, create another reference and repeat the paired validation.

See the [tool guide](../../../reference-tools/README.md) for acquisition, Java verification and work-directory requirements. No benchmark or fault run should repeatedly download live Gutenberg files.
