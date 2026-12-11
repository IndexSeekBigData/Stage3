# Reference corpus and search oracle

This Java 17 command-line module reuses the actual Ingestion parser, Indexing metadata/tokenizer and Search query parser. Its independent in-memory scorer is checked against the inherited SQLite search implementation, including complete membership, ranking, metadata and every result page. It does not implement a distributed worker or publish a live cluster generation.

## Build and verify the checked-in fixtures

From the repository root, using JDK 17:

```powershell
mvn -B -ntp -pl reference-tools -am package
$run = Get-Date -Format 'yyyyMMddTHHmmssfff'
java -jar reference-tools/target/reference-tools-1.0.0.jar verify `
  --bundle datasets/fixtures --work "data/reference-work/fixture-$run"
```

The work directory must not already exist. SQLite files created there are validation artifacts, not snapshots ready for distributed deployment. The small hand-derived fixtures cover a same-ID revision, removed terms, exact score ties, numeric tie-breaks, filters, repeated terms, AND and pagination.

## Acquire a real source selection once

The acquisition helper needs only Python's standard library. The default mirror is listed in Gutenberg's [official mirror list](https://www.gutenberg.org/MIRRORS.ALL); see the [automated-access policy](https://www.gutenberg.org/policy/robot_access.html) and [offline catalog documentation](https://www.gutenberg.org/ebooks/offline_catalogs.html).

```powershell
python tools/reference/acquire.py --out data/corpus-source
```

The helper saves the official catalog, pins its checksum and acquisition options, considers English text IDs in numeric order, uses gzip transport and at most two streaming downloads, with one shared limiter admitting the next request at least two seconds after the preceding response headers, and records raw-byte receipts. HTTP 404/410 and non-UTF-8 inputs are recorded as rejected candidates before source selection freezes. Candidate examination is bounded to the requested count plus the larger of 20 or one quarter of that count. Other network failures stop the run; rerun the same command to reuse completed, verified receipts. A changed cached file is an error, never a silent redownload. An orphan raw file without a receipt requires explicit inspection. Run only one acquisition process per output directory. Use --workers 1 for a single download worker; worker count cannot change ID ordering or the base/addition split. Decompressed UTF-8 bytes, not compressed HTTP bytes, determine revision checksums.

The final `selection.csv` freezes 1,000 base and 200 additional source files. This is a source-selection checkpoint, not proof of valid Java parsing or a completed oracle. The source URLs, catalog, receipts and rejected candidates are retained under ignored `data/`. Do not repeat this download during benchmark/fault runs. A complete first acquisition takes at least about 40 minutes from the delay alone; availability and transfer time add to that. Use a smaller count for an explicitly labeled smoke test.

## Prepare and cross-check both logical generations

```powershell
$run = Get-Date -Format 'yyyyMMddTHHmmssfff'
$runRoot = "data/reference-work/full-$run"
New-Item -ItemType Directory -Path $runRoot | Out-Null
java -Xmx2g -jar reference-tools/target/reference-tools-1.0.0.jar prepare `
  --source data/corpus-source --selection data/corpus-source/selection.csv `
  --out data/reference/full --work "$runRoot/sqlite" `
  --base-count 1000 --update-count 200 --queries 200 > "$runRoot/java-preparation-report.json"
if ($LASTEXITCODE -ne 0) { throw 'Java reference preparation failed' }
python tools/reference/verify_bundle.py data/reference/full
```

The source and output must be separate trees. Java strictly validates UTF-8, document markers, normalized English metadata, selected counts and IDs. It preserves exact raw bytes and derives body checksums from BookParser. It writes the canonical corpus manifest, base and updated generation manifests, one fixed query set and expected results for both generations. The updated generation contains the base plus the 200 additions. Same-ID replacement correctness is additionally checked by the separate committed synthetic bundle.

Query generation is deterministic, samples document-dependent requests across the whole base corpus, and includes document-frequency bands, AND queries, author/language filters, empty results, repeated terms and pagination. Report the actual generated mix when freezing the final corpus. Small smoke corpora may repeat equivalent requests; they are not substitutes for the full workload. No original publication years are invented.

Frequency bands use document presence, not vocabulary rank: frequent terms occur in at least 50% of base books; middle terms in at least 5% and fewer than 50% (sampled around 10%); rare terms in at most 1%, with a minimum count threshold of one for small corpora. `queries.json` records the thresholds and any small-corpus fallbacks. Freezing the full 1,000-book workload rejects unavailable bands, rather than silently presenting rare lookups as frequent searches.

Every expected query is cross-checked against SQLite; numerical score tolerance does not allow reordered or missing IDs. Near-tie order differences fail visibly rather than being hidden. SQLite mutation counters are not logical generation IDs. `bundle.json` is written last, only after both generations pass; interrupted preparation is not a valid reference bundle. Re-running with identical input and a fresh work directory accepts identical output bytes and refuses changed artifacts. Do not edit a completed bundle.

The 2 GiB heap is an example, not a measured lab budget. Validate memory usage against the physical inventory before full preparation. Record the tool commit, Java version, manifest/query hashes and actual outcome in the final corpus record. Keep large raw books and SQLite work data out of Git; freeze accepted manifests/oracle evidence through the documented evidence workflow once the full run succeeds.

## Freeze and retain the reference

The report-redirection example above uses PowerShell 7 (UTF-8 output). After Java preparation passes, freeze a new, empty evidence location and create a portable archive:

```powershell
python tools/reference/freeze.py --bundle data/reference/full `
  --java-report "$runRoot/java-preparation-report.json" `
  --out datasets/frozen/new-reference --archive data/exports/inverseek-reference-new.zip
```

This verifies the report's counts/hashes, bundle relationships and distinct query requests before export. Small manifests and oracle evidence go under datasets/frozen/; large expected-result JSON may be stored as deterministic gzip files with both decoded/stored checksums. The portable ZIP contains the exact raw inputs and runnable bundle, and every decoded archive entry is verified against the source. Keep that archive outside Git and retain/share it with the group for laboratory use. The metadata index records its byte size and SHA-256. Do not overwrite an existing frozen reference or archive.

## Serve the frozen mirror to ingestion

```powershell
python tools/reference/serve_mirror.py --bundle data/reference/full --port 8090
```

It binds to loopback by default. For laboratory peers, explicitly choose the lab interface with `--bind <H1-IP>` and configure firewall access. Serve the updated manifest to make all 1,200 fixed raw inputs available. The only book route is `/cache/epub/<id>/pg<id>.txt`, compatible with the inherited ingestion source URL pattern. `/health` identifies the pinned generation and book count. Set the inherited ingestion service environment variable GUTENBERG_BASE_URL to this mirror base URL. The server rechecks raw hashes before each response; modified sources give 503. It does not expose directories, manifests or arbitrary local files and does not implement document RF=2.

## Tests and limitations

```powershell
python -m unittest discover -s tools/reference -p 'test_*.py' -v
```

Tests cover Java/SQL equivalence and deterministic preparation, wrong scores/body hashes, selection counts, CSV quoting, malformed JSON, resumable receipts, local mirror routes and corruption rejection. Python validates transport/format integrity; Java remains authoritative for parsing and scoring. Passing local checks does not demonstrate physical distribution, discovery or fault tolerance.
