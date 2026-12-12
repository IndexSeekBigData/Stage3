# Interchangeable worker

One Java 17 executable contains the Ingestion, Indexing and Search capabilities. Configuration selects one or several roles. Change the configuration and restart to reassign roles; source edits and recompilation are unnecessary. Control is retained as a separate legacy application.

Without `cluster.config`, the worker uses the inherited **local files and SQLite**. Opting into the [common document protocol](../docs/architecture/document-coordination.md) adds verified HTTP replicas, Consul-owned tasks, retries and immutable revision segments. Generation publication, discovery and the two search backends remain pending. See the [laboratory guide](../docs/deployment/worker-laboratory.md) and [common deployment](../deploy/common/README.md).

```powershell
mvn -B -ntp -pl worker -am verify -Pworker-smoke
java -jar worker/target/inverseek-worker.jar --check-config deploy/nodes/local.properties
java -Xms128m -Xmx512m -jar worker/target/inverseek-worker.jar --config deploy/nodes/local.properties
```

The build produces `worker/target/inverseek-worker.jar`. Its role classes come from the existing service modules; their bundled libraries and `application.properties` resources are excluded when shading. Every role receives an explicit configuration, avoiding collisions between the inherited service property files.

## Coordinated mode

Set `cluster.config` to a separate cluster properties file, relative to the node file. This mode consumes shared document/index tasks and stores immutable objects under the worker data directory. Search fails with 503 until a generation backend exists; it never silently reads a mutable legacy index. `--check-config` validates both files, and portable deployment includes the referenced cluster file. Control remains a separate retained baseline application.

## Configuration and identity

Node files use UTF-8 Java properties. Unknown keys, invalid identities, roles, thread budgets and conflicting active ports fail startup. Relative `paths.data` resolves against the configuration file, never the shell working directory. Fixed role/admin HTTP pools default to 16 threads each. They are separate pools in the same JVM, not 16 workers or data members. Heap is per JVM; assess budgets after collecting hardware inventory.

`host.id` identifies the planned physical host; `machine_hostname` records the actual machine name. `worker.id` identifies a configured worker, `worker_instance_id` changes each boot, and a role `instance_id` includes the boot ID and role. Runtime evidence includes PID, Java version, ports, addresses, configuration and the executing JAR's SHA-256. A directory lock prevents multiple bootstrap workers from sharing the same local storage directory. It does not coordinate machines or prevent independently launched legacy services from writing that directory: keep legacy deployments separate.

The optional `RoleFactory` boundary separates role startup from lifecycle ownership. Future shared backend/coordinator clients must be created once per worker and registered with `WorkerRuntime.own` before startup; factories can then reuse those instances. Additional Search processes will use their own configuration/ports and eventually backend clients, not extra data members by accident.

## Health and traces

- `GET /internal/health` on the admin port reports process liveness, capabilities and assigned roles. A successful response does not imply usable or current search data.
- `GET /internal/ready` returns 503 until the distributed generation backend is implemented. Do not register this bootstrap as generation-ready in a gateway.
- Existing role endpoints retain their original semantics. Search can answer 503 when its local index has not been built.
- `runtime.json` is atomically replaced only after all selected listeners start. PID/boot identity must be checked; the file can remain after a process exits.

Worker lifecycle/request events are JSON Lines on stdout; inherited library/service diagnostics go to stderr. Request events carry `host_id`, actual machine, worker/boot/role IDs, `request_id`, `task_id`, `attempt`, `index_generation`, HTTP status and elapsed time. Client correlation IDs are bounded and validated. Task IDs are correlation only, not ownership proofs. Attempt and generation stay null until authoritative coordination/publication supplies them. The internal generation context attribute is reserved for that integration. Response headers identify the effective worker and role instance. Request bodies, query values and authorization headers are not logged.

Startup failure stops previously started listeners and releases owned resources. Ctrl+C/JVM shutdown closes listeners before shared resources. OS process termination can be abrupt, especially on Windows; it is not a drain or a completed distributed task handoff.

Coordinated background task events add authoritative attempt/session/token fields; their `output_sha256` remains separate from the executing JAR digest. Generation fields remain null until publication is implemented.

## Tests and limits

`WorkerTest` covers configuration, directory exclusion, liveness versus readiness, response correlation and cleanup after injected startup failure. The `worker-smoke` Maven profile runs `PackagedWorkerIT` after packaging: one unchanged JAR ingests, restarts as Indexing, restarts as Search, and starts with all three roles together. Evidence is retained under `worker/target/worker-smoke-evidence/<run>/`.

These are single-host checks. Distinct H1/H2/H3 execution and two active instances of each service per architecture require real laboratory runs after the distributed dependencies exist. No local process test establishes physical-node fault tolerance.
