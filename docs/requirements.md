# Requirement-to-evidence matrix

The assignment is authoritative. R01-R14 trace its requirements; E01-E02 are internal controls. All distributed evidence is **pending** until actual runs are recorded. Planned file locations are not proof that the files/results already exist.

| ID | Requirement / control | Planned evidence | Producer and later consumer |
| --- | --- | --- | --- |
| R01 | Two materially different architectures | Placement diagrams, artifact/lookup traces, A/B configuration | Backend implementation; final comparison |
| R02 | At least two active instances of each service on distinct physical computers, per design | Physical inventory, process list and executed operations | Deployment and distributed validation |
| R03 | Every worker can execute all three roles without source changes | Node-task matrix linked to task/request and host IDs | Worker configuration; validation and video |
| R04 | Global ownership, completion, retries; only complete documents indexed; automatic remote access | Claim/session/attempt ledger; remote fetch; takeover and stale-owner tests | Document protocol; both backends and chaos |
| R05 | Document/index placement, durability, replication, update visibility and central dependencies | Revision manifests, holder/partition host IDs, publication timeline, dependency diagram | Contracts and backends; integrity reconciliation |
| R06 | Automatic discovery and generation-aware routing | Join/remove/reentry timestamps, checks, effective upstream and response IDs | Gateway; availability/freshness measurements |
| R07 | Same corpus, tokenizer, queries and logical state; query equivalence | Frozen input hashes, generation manifest, full oracle and comparison output | Reference tools; backend validation before speed tests |
| R08 | Matched baseline plus at least three comparable scaling configurations | Run manifests P0-P3, host/process/thread counts, equal paired budgets | Profiles and pilot; benchmark interpretation |
| R09 | Throughput, mean/p95/max, errors, freshness, per-node resources and recovery | Raw timestamped load/monitor data and run-ID-to-figure map | Measurement tooling; architecture decision |
| R10 | Actual one-node failure with queries and ingestion/indexing active; conditional concurrent losses | Active task proof, injected event, requests throughout, restoration; justified topology limits | Chaos tooling and lab run; recovery claims |
| R11 | Reconcile acknowledged work before/during failure | External confirmation ledger, IDs/revisions/hashes, surviving and recovered holders, oracle checks | Storage acknowledgments; post-fault audit |
| R12 | One official PDF and reproducible repository | English README/report, exact versions, commands, configurations, source/data provenance | Documentation throughout; final submission |
| R13 | Lab video, unlisted YouTube, 4-7 minutes and maximum 10 | Both designs, actual hosts, routing/load/fault/recovery, timestamps and run IDs | Final lab demonstration |
| R14 | Individual oral defense, up to four minutes | Contribution, decision and measured result per student | Team contribution record and rehearsal |
| E01 | Keep hosts, workers, process replicas, data members and pools distinct | Common trace fields and run inventory | Contracts; all later evidence |
| E02 | Protect internal API and test revisions/partial publication/expired owners | Gateway 404 checks, regression fixtures and property-loss tests; additional network isolation run | Contracts and validation; supported-limit explanation |

Assignment sections 2-3 cover services, workers, coordination and routing; section 4 covers paired measurements and scaling; section 5 covers faults and integrity; sections 6-7 cover delivery and defense.

Repository naming differs from the assignment's `/stage_3` convention: the current remote is `IndexSeekBigData/Stage3`. Confirm/resolve that naming with the group before delivery; no remote rename has been performed. This does not change local development semantics.

## Worker bootstrap evidence

The common [worker](../worker/README.md) and [laboratory tooling](deployment/worker-laboratory.md) now provide configuration-based role assignment, process identity and local lifecycle checks. [Validation](deployment/worker-validation.md) records actual single-host results. R03 has local packaged-artifact evidence; its physical-host matrix, R02 active instances per architecture, and all distributed coordination/availability claims remain pending.

## Common document protocol evidence

The [document/task layer](architecture/document-coordination.md) now implements session/index-fenced claims and commits, two-copy HTTP verification, immutable revision segments, retries/resume, repair metadata and consistent exports. [Validation](deployment/coordination-validation.md) records real Consul/HTTP software checks. R04/R05 have local protocol evidence; distinct physical hosts, fault campaigns and generation publication/availability remain pending. Control is retained until its complete migration is validated.
