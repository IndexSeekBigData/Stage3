# Foundation validation record

Recorded on 2026-12-11. Import baseline: `c4f6dec205987e1ed94a182f963c76ecd3f7b187`. The reference foundation is an uncommitted change set on `codex/reference-foundation` at the time of this record; no validation of a later commit is implied.

## Inherited Java regression suites

Executed from the repository root using Eclipse Temurin 17.0.21 and Maven 3.9.11:

```powershell
mvn -B -ntp test
```

| Module | Tests | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| Ingestion | 31 | 0 | 0 | 0 |
| Indexing | 38 | 0 | 0 | 0 |
| Search | 30 | 0 | 0 | 0 |
| Control | 36 | 0 | 0 | 0 |
| Total | 135 | 0 | 0 | 0 |

Result: BUILD SUCCESS. Counts are from generated Surefire XML reports under each module's ignored `target/surefire-reports/`. The default reactor does not run opt-in system integration tests or JMH measurements.

## Reference bundle

```powershell
python tools/reference/verify_bundle.py datasets/fixtures
python -m unittest discover -s tools/reference -p 'test_*.py' -v
```

Result: four document revisions, two generation manifests and twelve synthetic query cases passed format/integrity validation. Ten unit tests passed, including altered document bytes, changed manifests/queries, duplicate books, unknown revisions, unsafe paths and incorrect expected pagination. The test runner uses temporary copies and does not modify the source bundle.

The checker verifies artifact checksums and relationships, not Java tokenization or ranking. Synthetic expected results are hand-derived. Recomputing body hashes and cross-checking expected search results against Java are still required at the corpus/oracle checkpoint.

## Other checks and remaining work

Git diff whitespace check passed for the changes. Git attributes force LF for checked-in fixture CSV/JSON/raw text so Windows checkouts preserve their byte identities. Read-only GitHub refs checks confirmed the two pinned source/import commits on the recorded date.

The full 1,200-book corpus, 200-query oracle, mirror acquisition tools, measured lab inventory, distributed backends, discovery, fault tests and comparative measurements are not completed by this checkpoint. The three-/two-computer profiles are plans, not proof of laboratory deployment.
