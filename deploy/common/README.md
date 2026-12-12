# Common coordination deployment

## Versions and prerequisites

Use the common Java 17 worker built from this repository and Consul **2.1.1** on each coordination node. The exercised runtime is Temurin 17.0.21, Maven 3.9.11 and PowerShell 7. Consul's official archive includes its Business Source License text; retain and review that license with the distributed tools. No Consul executable is checked into this repository.

Official distribution: [Consul 2.1.1](https://releases.hashicorp.com/consul/2.1.1/). The exercised Windows AMD64 archive's official SHA-256 is `17d419b78357d34d04e2008bf0e12e490c681d657c546abdaadc12ed89e1dcc4`. Verify the archive for the target OS/architecture against the corresponding official checksum list; do not apply the Windows checksum to Linux. Local tests used a development agent, not a measured three-server quorum deployment.

## Physical configuration

Complete the [lab inventory](../../docs/lab-inventory.md) first. Copy `consul-server.hcl` to each host's private configuration area and replace all placeholders with unique node names, real IPs and distinct absolute data directories. The three-computer profile uses three Consul servers, one per computer, with `bootstrap_expect=3`. Start in the foreground:

```powershell
consul validate C:/lab/config/consul.hcl
consul agent -config-file=C:/lab/config/consul.hcl
```

Use the local agent's loopback HTTP address in `cluster.properties`. Consul's HTTP API remains bound to loopback in this template; worker-to-worker artifacts use the worker admin endpoints on the lab network. Firewall checks must cover actual listeners and both transports:

| Listener | Default port | Transport |
| --- | ---: | --- |
| Consul local HTTP API | 8500 | TCP, local only |
| Consul server RPC | 8300 | TCP |
| Consul LAN gossip | 8301 | TCP and UDP |
| Consul WAN gossip on servers | 8302 | TCP and UDP |
| Worker admin / artifact transfers | 7100 | TCP |

DNS and gRPC listeners are disabled by the supplied template. Check actual Consul version/configuration and OS reservations, not just free TCP ports. Scripts do not change firewall policy, start system services or modify an existing Consul installation. Stop a foreground agent with Ctrl+C; stopping one server is not the same as safely removing its peer from an existing quorum.

When only two computers are available, use the already documented development fallback: a separately initialized one-server Consul on H1 and a client agent on H2, not a two-server quorum claimed to tolerate one loss. That fallback needs its own namespace/data directories and has a single coordination dependency. Do not repoint an initialized three-server cluster at `bootstrap_expect=1` or reuse its Raft directory as a shortcut.

Copy `cluster.properties` to `data/lab-config/cluster.properties`, fill in all holder IPs and retain `placement=physical`. Set `holders` to distinct physical machines' reachable admin URLs. For the two-computer fallback list only the two actual holders. Set the same namespace/configuration on workers participating in the same experiment. Enable it from a copied node file:

```properties
cluster.config=cluster.properties
```

That path resolves relative to the node properties file. `--check-config` checks both files. Task executor threads (`tasks.threads=4`) are distinct from the per-role HTTP pools. `deploy-node.ps1` includes the referenced cluster configuration and rewrites its node reference to a portable relative path. It does not include credentials; the Consul token is read from the named environment variable, normally `CONSUL_HTTP_TOKEN`.

Start/stop the worker using the existing [launcher guide](../../docs/deployment/worker-laboratory.md). The admin health response identifies coordinated storage and whether a renewal session is locally present. Search/readiness still return 503 in this mode until a generation backend is available.

## Submit immutable work and inspect it

Serve the already verified full reference bundle on H1 using the existing mirror tool. It must include the revisions that the selected manifest rows name:

```powershell
python tools/reference/serve_mirror.py --bundle data/reference/full --generation generation-updated.json --bind 0.0.0.0 --port 8090
pwsh -File scripts/submit-corpus-tasks.ps1 -ManifestPath datasets/frozen/full/corpus-manifest.csv -WorkerAdmin http://H1_IP:7100 -MirrorBase http://H1_IP:8090 -Split base -LedgerPath data/ledgers/base-submissions.jsonl
pwsh -File scripts/submit-corpus-tasks.ps1 -ManifestPath datasets/frozen/full/corpus-manifest.csv -WorkerAdmin http://H1_IP:7100 -MirrorBase http://H1_IP:8090 -Split addition -LedgerPath data/ledgers/addition-submissions.jsonl
```

The script deliberately redirects sources to the controlled mirror rather than repeatedly downloading from Gutenberg. Submission acknowledgment is separate from document/segment confirmation. Repeating the same task/source is idempotent. Explicit revision URLs can also be submitted through the internal JSON API; a mirror presenting another revision is rejected by SHA-256.

| Admin API | Operation |
| --- | --- |
| POST `/internal/tasks` | JSON `book_id`, `revision`, `source_url`; returns accepted/existing task with HTTP 202 |
| GET `/internal/tasks` | Consistent global task state, owner, attempt and errors |
| POST `/internal/tasks/resume?task_id=...` | Explicitly resume terminal work without erasing history |
| GET `/internal/audit/{section}` | `documents`, `segments`, `attempts`, `receipts`, `resumes`, `repairs` |
| GET `/internal/cluster` | Local coordination/session/executor status |
| PUT/GET `/internal/artifacts/{key}` | Immutable internal replica transfer; key and bytes must agree |

In coordinated mode the Ingestion role also accepts POST `/ingest/{book_id}?revision=...` against its configured mirror base. Indexing consumes only tasks created atomically after document confirmation; its `/index/status` lists indexing tasks. This is not an API-compatible replacement for legacy Control's direct `/index/update` pipeline.

Before a fault run and after reconciliation, export to a host outside the worker being stopped:

```powershell
pwsh -File scripts/export-coordination.ps1 -ConsulUrl http://127.0.0.1:8500 -Namespace inverseek/lab -OutputDirectory data/coordination-exports/before-fault -IncludeSnapshot
```

Use a new/empty output directory each time. The export includes one consistent KV view, decoded confirmations, observed Consul index, file checksums and optional Consul snapshot. Snapshot restoration is an explicit recovery operation for a suitably prepared cluster; this script never restores, deletes keys or resets a live cluster. Later fault tooling must continuously preserve new confirmations during the failure window.

## Reproduce software tests

```powershell
$env:CONSUL_BINARY = 'C:/tools/consul-2.1.1/consul.exe'
mvn verify -Pworker-smoke
```

The suite launches and terminates isolated development agents on available test ports. It covers session/transaction behavior, real HTTP replicas, independent worker directories, same-ID new revisions, terminal retries, repair and transfer deadlines. `ClusterIT` is skipped if `CONSUL_BINARY` is absent; the default baseline tests remain usable without Consul. All local multi-host labels use explicit `process-simulation` and are not physical placement evidence.

See the [protocol](../../docs/architecture/document-coordination.md) and [validation record](../../docs/deployment/coordination-validation.md) for implemented guarantees and pending laboratory work.
