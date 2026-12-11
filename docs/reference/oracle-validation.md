# Corpus/oracle tooling validation

Recorded on 2026-12-11. Parent commit: `c2cc3fa` (reference foundation). The tested tools are the local change set prepared after that commit, not code claimed to exist in the parent. No final 1,200-book corpus is certified by this record.

## Automated checks

- Root `mvn -B -ntp package`: 135 inherited service tests and 10 new reference tests passed. The affected module was subsequently rebuilt/retested after the final integrity and sampling changes.
- `python -m unittest discover -s tools/reference -p 'test_*.py' -v`: 19 tests passed (10 bundle checks, 6 acquisition checks, 3 HTTP mirror checks).
- The executable JAR verified the committed hand-derived bundle: four document revisions, two generations, 24 query/generation cases, including complete SQLite pagination.
- The Java tests also prepared two independent small corpora and required byte-identical manifests, queries and expected outputs across runs. Corrupted body hashes/scores, wrong counts, malformed CSV/JSON and path traversal were rejected.

The commands used JDK Eclipse Temurin 17.0.21, Maven 3.9.11 and the available Python runtime. Java parsing and tokenization were used directly; no Python approximation produced the oracle.

## Real-source smoke run

Acquisition downloaded the official catalog once and four UTF-8 source files from `https://gutenberg.pglaf.org`, a listed Gutenberg mirror. This is a deliberately small smoke dataset: base IDs 1, 2, 3 and added ID 4. Source files, receipts, the catalog and outputs remain under ignored `data/`.

```powershell
python tools/reference/acquire.py --out data/corpus-source-smoke --count 4 --base-count 3

# Use a new work directory for each invocation.
java -Xmx1g -jar reference-tools/target/reference-tools-1.0.0.jar prepare `
  --source data/corpus-source-smoke --selection data/corpus-source-smoke/selection.csv `
  --out data/reference/smoke-final --work data/reference-work/<unique-run> `
  --base-count 3 --update-count 1 --queries 200

python tools/reference/verify_bundle.py data/reference/smoke-final
```

Result: 200 distinct request specifications, checked against SQLite in both the three-book base and four-book updated generations. The generated mix contained 20 cases in each category: rare/middle/frequent document-frequency bands, two-/three-term AND, author filter, language filter, empty membership, pagination and repeated terms. Frequency labels are relative to this tiny corpus, not evidence of production workload coverage.

| Artifact | SHA-256 |
| --- | --- |
| Catalog snapshot | `8c06ec1c46751dc184b640b8a8ed5842c873ae3b621d575f8e76837f12f33eb6` |
| Source selection | `e859063b1772566f68a76eee0de0831a4b840152ca86b9e2e4a1cd38fa8e72fe` |
| Corpus manifest | `128d6bd4fb2debe54425fc91d89adb06ff69dfd304010c4f13c1bbd57a6bbb63` |
| Base generation | `e07f3c2c26b53f2ecd6b7c4c7282d55ea3ceb60c045abaa27103c76a89f4274f` |
| Updated generation | `ca0d299090a5b49c8d913748a8c14f66590e1ed0fb065bcc8505559314fbdd65` |
| Final query set | `fd3e31c22fb49c30cd05efcf3dbc21209574be0d9ad293a102286cbecdc8cebe` |
| Tested executable JAR | `f49992cc9fe6e058e5a817a99487be5a5a9a1495a3039631ca0b3ccd4e7fe035` |

JAR byte identity is recorded for this local run; byte-identical JAR builds are not claimed. Logical reference artifacts are deterministic for the same frozen inputs and tool implementation.

## Remaining acceptance work

Acquire/freeze the 1,000+200 real corpus, run the 200-query oracle at that size, record the actual query mix and memory usage, and preserve the accepted manifests/oracle evidence. If a selected input fails Java validation, preparation fails; do not silently substitute books in a paired experiment. The synthetic replacement cases remain separate from addition-only production updates.

No distributed storage, discovery, failure tolerance or comparative performance has been measured by these local tests. The small smoke results cannot be used as final benchmark figures.
