# Reference scope and acceptance gates

This document defines the first implementation boundary and its dependencies. The general plan remains the organizing guide. Its original four/five-computer layout is replaced for this project by the [three-computer profile and two-computer fallback](../architecture/deployment-profiles.md).

## Reference baseline

Use the immutable commits in [baseline.json](baseline.json); do not change Stage 2 or merge unrelated changes to obtain the reference. Keep the existing service contracts and unit tests as regression checks. Capture actual build results separately from IDE inspection warnings.

The new root README describes current behavior and planned behavior separately. Component READMEs and `docs/deployment` are inherited local-service documentation until explicitly migrated. Historical benchmark scripts are tools, not evidence for the distributed comparison.

## Required reference artifacts

1. A fixed corpus of 1,000 base documents and 200 additional documents, identified by exact source bytes and parsed-body SHA-256. Select English-language books with stable, available plain-text sources. Freeze the accepted ID list after acquisition; no silent substitutions during experiments.
2. Resumable, rate-limited acquisition into a local mirror. Prefer an existing verified corpus or a bulk-download source intended for automated access. Check source access rules before downloading; service failure/retry benchmarks use the mirror, not repeated live Gutenberg requests.
3. Separate synthetic fixtures for same-ID revisions, changed/removed terms, metadata filters, empty results, ties and pagination. Synthetic IDs are reserved outside the selected Gutenberg corpus. They do not inflate its size.
4. Immutable logical generation manifests specifying exactly one revision per book. Dataset identity and generation identity are independent of SQLite's local mutation counter.
5. A fixed set of 200 queries and an oracle for every evaluated generation: complete ordered membership, totals, scores and requested pages. Produce the real oracle with the Java parsing/tokenization semantics and verify it against the imported single-node services.
6. Requirement-to-evidence mapping and an honest inventory. Missing hardware details remain unverified, not guessed.

## Dependencies on later work

| Consumer | Contract fixed here |
| --- | --- |
| Document store and task claims | Book ID plus immutable revision; raw/body checksums; no index task before document confirmation. |
| Both index backends | Same document versions, tokenizer, metadata, scoring, tie-breaks and statistics. |
| Publisher and recovery | Candidate generation cannot overwrite a served generation; publication includes authority and immutable artifact identity. |
| Discovery and routing | Readiness for an explicit generation, not merely an open HTTP port. |
| Validation | Independently expected results, reindexing an existing ID, stale-owner and partial-publication cases. |
| Benchmarks and chaos | Frozen corpus/query hashes, comparable resource budgets, cohorts, run IDs and confirmation ledger. |

## Checkpoints

**Foundation checkpoint:** provenance, semantic and generation contracts, deployment constraints, requirement matrix, and small validated synthetic artifacts are ready. This is not completion of the full reference work.

**Corpus/oracle checkpoint:** acquisition, local mirror, frozen real corpus, 200 queries, generation oracles and compatibility checks have succeeded, with commands and actual outcomes recorded. Do not mark the reference gate complete before this checkpoint.

**G1:** reference semantics and manifests fixed. **G2:** both distributed designs and routing pass the same correctness cases. **G3:** benchmark/fault configurations and restoration pass the pilot. **G4:** final claims map to measured evidence.

Commit at coherent checkpoints. Commit titles describe the feature without internal block/step numbers. The repository owner performs commits and pushes.

## Intermediate publication states

The frozen base and final updated generations are reference anchors, not the only states a live publisher may produce. Publication batches must emit their exact immutable logical manifest, including the selected revision for every book. A result from a partial update must never be compared to the final 1,200-book oracle as if the states were equal.

During backend/publication implementation, add the snapshot-oracle adapter for each evaluated intermediate manifest before closing distributed validation. The reference engine already selects arbitrary known revisions from a generation manifest and scores that selected set; the complete input archive retains every required raw revision. Keep the same frozen corpus manifest and query set when deriving another state's expectations. Do not shorten or regenerate the input manifest just to obtain a partial-state oracle, because that would change its identity. SQL cross-checking is an offline validation step, not work to add to timed search requests.

This is a dependency of generation publication and distributed validation, to be resolved before benchmarking and freshness/fault campaigns. The full-corpus reference acceptance does not claim that a live intermediate-publication harness is implemented.
