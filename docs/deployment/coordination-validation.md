# Common coordination validation

## Executed environment and scope

Software validation uses Temurin 17.0.21, Maven 3.9.11, PowerShell 7 and an actual Consul 2.1.1 development agent on one Windows physical machine. Multi-worker replicas are explicitly marked `process-simulation`; no result establishes separate physical computers, a production Consul quorum, power-loss durability, a distributed search generation or benchmark performance.

The official Windows AMD64 Consul archive was downloaded outside the repository and checked against its published SHA-256 (`17d419b78357d34d04e2008bf0e12e490c681d657c546abdaadc12ed89e1dcc4`). No executable or dataset was added to Git.

## Automated checks

```powershell
$env:CONSUL_BINARY = 'C:/tools/consul-2.1.1/consul.exe'
mvn verify -Pworker-smoke
```

The reactor contains 152 unit tests: the 146 retained service/reference tests, three worker lifecycle/configuration tests, two artifact/placement tests and one stalled-body transfer test. All passed. Four integration tests also passed: the packaged baseline worker test plus three real-Consul coordination cases.

| Check | Executed result |
| --- | --- |
| Concurrent acquisition | Eight claimants race; exactly one owns the task |
| Stale owner | Destroyed/expired session cannot publish its completed-looking output |
| Actual TTL expiry | Unrenewed real session expires; another owner takes over with a higher attempt and distinct token |
| Atomic dependency | No Indexing task before document confirmation; manifest, completion, receipt and dependent task appear together |
| Duplicate confirmation | A completed attempt cannot commit again |
| Retry/resume | Three automatic failures become terminal; explicit resume preserves history and increases the cumulative attempt |
| Physical placement guard | Two logical holder IDs reporting the same machine are rejected in physical mode |
| Storage integrity | Traversal, partial names, mismatching writes, corrupt stored bytes and malformed UTF-8 are rejected |
| Transfer deadline | A response with received headers and a stalled body times out rather than retaining work indefinitely |
| Coordinated pipeline | Ingestion and Indexing use different worker directories and real HTTP replicas; Indexing retrieves the confirmed raw input remotely |
| Same-ID update | Both raw revisions and immutable segments remain separate; changed metadata/terms do not overwrite the old segment |
| Invalid input/source | Malformed task JSON is rejected; wrong source revision exhausts its budget without confirming data |
| Replica repair | One holder stops; the surviving verified bytes are copied/reread to another holder and holder metadata changes by CAS |
| One-copy limit | With only one eligible holder, new work cannot obtain RF=2 or create an Indexing task |
| Resource cleanup | Shared/background resources close while the worker still holds its data-directory lock |

Raw Surefire/Failsafe XML/text reports remain under each module's ignored `target/`. Consul logs and node configurations are retained under `worker/target/coordination-evidence/<run>/`; the packaged worker test retains its existing `worker-smoke-evidence/` reports. The local validation summary records build/test counts, artifact digest and evidence locations under `worker/target/coordination-summary.json`.

## Process/script workflow

An isolated smoke workflow also launched actual separate worker JVMs using the existing background launcher and a frozen fixture mirror. It:

1. Started a real isolated Consul agent and mirror on verified available test ports.
2. Started an Ingestion worker and Indexing worker with different data directories and explicit process-simulation placement.
3. Submitted the same frozen revision twice through `submit-corpus-tasks.ps1`; one document task and one dependent Indexing task completed.
4. Exported exactly two authority confirmation receipts, a consistent KV view, checksums and a real Consul snapshot through `export-coordination.ps1`.
5. Prepared a bundle in a directory containing spaces and verified that its included cluster configuration resolved within the moved bundle.
6. Stopped the launched workers, mirror and Consul processes.

Raw reports are retained under `data/coordination-script-smoke/<run>/report.json`, with per-process logs, submission observations, exported snapshot and configuration. This checks separate JVM execution on one machine; it is not the physical node-task acceptance matrix.

All three new/updated PowerShell scripts parsed successfully. A rendered copy of the Consul HCL server template passed `consul validate`; real IP connectivity/firewall/quorum deployment was not inferred from syntax validation. An encountered UDP reservation during local smoke preparation reinforces the requirement to check UDP as well as TCP; no firewall or OS reservation was modified.

## Remaining acceptance work

The common software protocol is ready for the next backend work. Physical RF placement, worker takeover on actual machines, three-server quorum behavior, cross-host clocks/network and fault campaigns remain pending. The source mirror and coordination dependencies must be included in the eventual availability analysis.

Both generation publishers/readers still need their own guarded preparation/activation, oracle validation, readiness and discovery integration. Retain Control until that migration is complete. Future measurement/chaos tooling must collect confirmations continuously outside the fault target; one exported snapshot is not a continuous acknowledgment ledger. No live search/backend or physical-node availability guarantee is claimed by this validation.
