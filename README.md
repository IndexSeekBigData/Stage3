# InverSeek - Distributed Search Cluster

InverSeek searches Project Gutenberg books using Java 17 services. This repository starts from the working Ingestion, Indexing, Search and Control services imported from Stage 2. The distributed designs below are planned work; they are not implemented or validated yet.

## Current baseline

The import is pinned to commit `c4f6dec205987e1ed94a182f963c76ecd3f7b187`, derived from Stage 2 commit `847e1ac632881a554c57875c3fe13e2906e4e01d`. See [provenance](docs/reference/baseline.json).

The existing deployment uses local files, a single SQLite index writer and Control's local queue. Its scripts launch processes on one computer. Existing tests do not establish distributed consistency or physical-node fault tolerance.

| Component | Existing responsibility |
| --- | --- |
| [Ingestion](ingestion-service/README.md) | Retrieve books and publish complete documents. This is the crawling role. |
| [Indexing](indexing-service/README.md) | Build postings and publish the local SQLite datamart. |
| [Search](search-service/README.md) | AND queries, relevance ranking, metadata filters and pagination. |
| [Control](control-module/README.md) | Coordinate the inherited local pipeline. Retained until its replacement covers its functions. |

## Interchangeable worker

The [common worker](worker/README.md) packages all three role capabilities in one Java 17 executable. Roles are selected by node configuration and restart, with per-host/worker/boot identities, JSON request traces, a directory lock and process launch/deployment scripts. See the [laboratory guide](docs/deployment/worker-laboratory.md). The default mode retains local files/SQLite. An opt-in [common coordination layer](deploy/common/README.md) now produces RF=2-verified documents and immutable revision segments with Consul-owned tasks, retries and repair. Software validation uses real Consul/HTTP on one physical development host; physical placement, generation backends, discovery and readiness remain pending.

## Planned comparison

- **Local snapshots:** Search instances read complete immutable SQLite generations distributed automatically.
- **Partitioned index:** Search instances read an immutable generation partitioned across Hazelcast members, with backups on different physical hosts.

Both designs will share document storage, task ownership, corpus, query semantics, readiness rules and experimental controls. Increasing the number of processes is a scaling profile, not a third architecture.

Three physical computers are expected. A two-computer development profile remains possible, with explicitly reduced fault-tolerance claims. See the [deployment profiles](docs/architecture/deployment-profiles.md).

## Build the inherited services

Use JDK 17 and Maven. These PowerShell commands affect only the current terminal:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
java -version
mvn -B -ntp test
```

Read the [inherited deployment instructions](docs/deployment/configuration-matrix.md) for the existing single-host scripts. They are not distributed-cluster deployment instructions. [System tests](system-tests/README.md) require their documented managed deployment.

## Reference work and evidence

- [Scope and acceptance gates](docs/reference/scope.md)
- [Recorded foundation validation](docs/reference/validation.md)
- [Corpus/oracle tooling validation](docs/reference/oracle-validation.md)
- [Search and generation contracts](docs/architecture/reference-contracts.md)
- [Corpus and reference artifacts](datasets/README.md)
- [Requirement-to-evidence matrix](docs/requirements.md)
- [Laboratory inventory](docs/lab-inventory.md)

Validate the checked-in synthetic reference bundle without downloading anything:

```powershell
python tools/reference/verify_bundle.py datasets/fixtures
python -m unittest discover -s tools/reference -p 'test_*.py'
```

The validator uses Python's standard library. The synthetic bundle is a small integrity/format fixture, not the 1,200-book corpus, the 200-query oracle or benchmark evidence. The [reference tools](reference-tools/README.md) acquire source files, generate deterministic query sets and cross-check Java oracle results against SQLite. The [full reference](datasets/frozen/full/README.md) now records the validated 1,000+200 corpus, 200-query oracle and portable archive identity. Distributed implementation and laboratory evaluation remain pending.

Historical benchmark tools are retained under `benchmarks/`. Their original results were not imported, and their measurements do not establish distributed performance. No cluster measurements or final architecture recommendation are available yet.
