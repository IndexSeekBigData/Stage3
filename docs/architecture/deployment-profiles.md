# Physical deployment profiles

The team reports three physical computers, with occasional availability of only two. CPU, RAM, OS and network remain unverified. This profile supersedes the general PDF's assumed dedicated H0 plus three/four workers. It does not add a fourth computer by renaming a process.

## Three-computer reference deployment

| Physical host | Application | Supporting infrastructure |
| --- | --- | --- |
| H1 | Worker capable of crawling, indexing and search | Consul server/agent, gateway, Consul Template, local corpus mirror; load generator/monitor if no separate host is available. |
| H2 | Same deployed worker software | Consul server/agent. |
| H3 | Same deployed worker software | Consul server/agent. |

Infrastructure and worker roles are distinct even when they share H1. Capture H1's aggregate resource use and load-generator saturation; a fourth load-generation computer is not assumed. Choose heap/thread budgets only after inventory and pilot, identically in paired A/B runs.

In design B, run exactly one Hazelcast data member per physical worker host. Additional Search instances are clients. Verify primary and backup host IDs, not just member IDs. Keep document RF=2 on distinct physical hosts in both designs. Existing scripts that share local paths do not implement this layout.

| Profile | Application worker hosts | Crawl / Index / Search processes per host | Classification |
| --- | --- | --- | --- |
| P0 | H1, H2 | 1 / 1 / 1 | Matched baseline; H3 may host Consul only. |
| P1 | H1, H2, H3 | 1 / 1 / 1 | Physical worker scaling. |
| P2 | H1, H2, H3 | 1 / 1 / 2 | Process scaling at fixed host count. |
| P3 | H1, H2, H3 | 1 / 1 / 3 | Process scaling at fixed host count. |

These are planned campaign profiles, not measured deployments. P0 keeps the same supporting infrastructure running in A/B. Distinguish application hosts from physical hosts consumed by infrastructure. If RAM or the gateway limits P2/P3, revise budgets symmetrically before the paired campaign and record the reason.

## Two-computer development fallback

Use H1 and H2, both capable of all application roles. Co-locate gateway/mirror on H1. A simple development coordinator may be a single Consul server on H1, explicitly configured separately from the three-server reference cluster. This is a separate deployment, not an in-place way to shrink a live three-server cluster. Use isolated data directories and restore from the declared input baseline.

If the final campaign must use only two PCs, P0-P3 can use 1, 2, 3 and 4 Search processes per host respectively, with one crawling/indexing instance per host. All three increments are process scaling. Keep one Hazelcast data member per host, and show resource growth. The instructor's benchmark allows process scaling when labeled; it does not demonstrate physical scale-out beyond two computers.

## Failure limits and valid claims

- Three PCs, P1: stop/isolate H3 with active tasks and requests, and place the publisher there to test takeover. H1/H2 retain Consul quorum and at least two data members. RF=2 may be temporarily degraded and must be repaired from surviving verified copies. Continuity and integrity still need measurement.
- Two active data members, including P0: a minimum-two Hazelcast protection rule can stop protected operations after one member is lost. Backup data survival is not service availability. RF=2 cannot confirm new documents while only one physical holder remains.
- Two-PC fallback: loss of H1 also loses the fixed coordinator and public gateway. Loss of H2 leaves the coordinator but not the same quorum/data-member conditions as the three-PC deployment. Label observed outages and recovery honestly. Do not call two colocated coordination processes two independent failure domains.
- With three PCs, losing two leaves one application host and no majority of a three-server Consul cluster. It is at most an explicit limit experiment; losing all three leaves no survivor. With two PCs, losing both is not a surviving-cluster experiment. Justify unrun cases instead of inventing resilience.
- A minimum-two Hazelcast protection rule is not a general majority protocol for larger future clusters. Do not extrapolate a single isolated host test to arbitrary partitions.

Development and functional checks can proceed on two PCs. Prefer three for the final availability/fault comparison. If only two are available, record the reduced topology and limits in every affected run and in the final report. Never pool measurements from the two profiles as equivalent repetitions.
