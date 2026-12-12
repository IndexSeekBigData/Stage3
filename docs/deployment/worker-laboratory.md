# Worker laboratory preparation

## Status and scope

The common worker and local launch/deployment tooling are implemented. The team expects three physical computers, occasionally two. Their hardware, OS, IP addresses, clock offsets and cross-host connectivity remain unverified. Template host labels are not evidence of physical placement.

This is the foundation for both planned index backends, not the distributed cluster itself. Keep [deployment profiles](../architecture/deployment-profiles.md), [reference contracts](../architecture/reference-contracts.md) and [requirements](../requirements.md) as the common acceptance criteria. One shared storage/coordinator lifecycle per worker and explicit role factories allow the later document protocol and A/B index adapters to replace local access without rewriting launch/identity handling.

## Collect real inventory first

On each physical computer, run PowerShell 7:

```powershell
pwsh -File scripts/collect-node-inventory.ps1 -HostId H1 -OutputPath data/lab-inventory/H1.json
```

Use H2/H3 on the other machines. The JSON records actual hostname, collection time, OS/architecture, RAM when available, CPU counts, Java output, interfaces and free space. Missing fields are null with notes; no hardware is inferred from host labels. Optional `-Peers @('actual-h2-ip','actual-h3-ip')` performs bounded TCP probes of `7001,7002,7003,7100` by default. A failed probe may mean no listener or a firewall; a successful TCP handshake is not a protocol/integrity check. Raw reports are ignored under `data/`; record relevant verified values in [the inventory table](../lab-inventory.md) before choosing experiment budgets. Check Python/Maven versions, storage type, clock synchronization/offset and required UDP separately.

The launcher/probe scripts have been checked on Windows. Linux inventory collection is best effort; automatic process ownership supports Windows and Linux. For other operating systems use the foreground Java command and validate deployment before claiming support.

## Build and configure

Install JDK 17; use Maven only on the build machine. All runtime hosts receive the same JAR and need Java 17. Start with a conservative 512 MiB JVM heap for local smoke testing, then choose equal paired budgets using measured hardware; this is not a distributed benchmark budget.

```powershell
mvn -B -ntp -pl worker -am verify -Pworker-smoke
java -jar worker/target/inverseek-worker.jar --check-config deploy/nodes/local.properties
```

The `h1.properties`, `h2.properties`, `h3.properties` files under `deploy/nodes/` intentionally contain invalid `REPLACE_WITH_*_IP` placeholders. Copy them to `data/lab-config/`, replace the advertised IP with each actual reachable host address and the source URL with the verified H1 mirror address, and choose a storage path relative to the copied file. Do not commit machine-specific IP configurations. `bind.host=0.0.0.0` accepts IPv4 interfaces; `advertise.host` must be a reachable address, never a wildcard. Loopback-only local configuration is provided separately.

Each computer may use the same ports because it has a distinct IP:

| Listener | TCP port | Current purpose |
| --- | --- | --- |
| Ingestion | 7001 | Inherited ingest/status/list API |
| Indexing | 7002 | Inherited index/rebuild/update/status API |
| Search | 7003 | Inherited search/books/filters API |
| Worker admin | 7100 | Internal liveness/runtime and readiness gate |
| Reference mirror on H1 | 8090 | Existing frozen Gutenberg-shaped source mirror |

Restrict these listeners to the laboratory network using the host's network policy. Scripts do not alter firewalls. There is no authentication in this bootstrap; its admin/role ports are internal, not public gateway routes. Future Consul, Hazelcast and gateway ports must be documented and checked when those components are added; none are silently started here.

`roles=ingestion,indexing,search` enables all capabilities. For a Search-only process, use `roles=search`, a distinct `worker.id`, data directory, admin and Search ports. Unassigned role ports do not bind. Port zero is available for automated tests, not published lab configuration. Restart applies assignments; live KV role reassignment belongs to later coordination work.

## Start, stop and package a node

```powershell
pwsh -File scripts/start-worker.ps1 -JarPath worker/target/inverseek-worker.jar -Config deploy/nodes/local.properties
pwsh -File scripts/stop-worker.ps1 -DataDirectory data/workers/local-worker
pwsh -File scripts/deploy-node.ps1 -JarPath worker/target/inverseek-worker.jar -Config deploy/nodes/local.properties -Destination data/node-bundles/local-worker
```

Specify `-JavaExe 'C:/path/to/jdk-17/bin/java.exe'` when Java is not on PATH. The launcher caches the JAR by SHA-256 and snapshots effective absolute configuration per launch, separates stdout/stderr logs and checks PID plus boot identity through HTTP liveness before recording success. Duplicate launches are refused. Stop verifies PID, creation time and both JAR/config command arguments before terminating the recorded process. It cannot stop arbitrary Java processes. Stop is an OS termination, not a graceful distributed drain; for JVM shutdown handling use the foreground Java command and Ctrl+C.

Deployment produces a portable directory with the JAR, canonical `node.properties`, helpers and a file SHA-256 manifest. Destination must be new or empty. The bundled data path is relative (`data`) so moving the bundle does not retain the build machine's storage location. Copy this directory to the corresponding host using an agreed transport; no remote account, SSH server or installer is assumed. Verify the manifest after transport. From the bundle directory:

```powershell
pwsh -File ./start-worker.ps1 -JarPath ./inverseek-worker.jar -Config ./node.properties
pwsh -File ./stop-worker.ps1 -DataDirectory ./data
```

Do not treat a stale `runtime.json` or launcher record as a running process. Match PID/boot identity and call liveness. Distributed readiness deliberately stays 503, even if the local index is searchable.

## Evidence required later on physical hosts

For each real H1/H2/H3, preserve actual inventory, deployed artifact SHA, configuration hash, worker runtime and request traces proving actual role operations. Reassign each host through all three roles without rebuilding and record the same artifact hash and stable host identity. A role responding on a port is insufficient: ingest a known fixture, index its completed revision and query it, checking results against the reference. Once remote document access exists, repeat across distinct hosts instead of relying on shared local files.

The two-computer fallback is for development with reduced availability claims, as described in the profiles. Three logical IDs or three local processes never substitute for three physical computers. The final architecture-specific active-instance, fault, discovery and integrity matrices remain pending until later laboratory validation.
