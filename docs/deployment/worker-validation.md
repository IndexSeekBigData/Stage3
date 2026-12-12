# Worker bootstrap validation

## Executed scope

Validated on one Windows development computer using Eclipse Temurin 17.0.21, Maven 3.9.11 and PowerShell 7. These results establish local packaging, configuration, role reassignment and process lifecycle behavior. They do not establish three physical computers, remote storage, discovery, task ownership, replicated availability or distributed correctness.

## Reactor and packaged artifact

Executed from the repository root:

```powershell
mvn verify -Pworker-smoke
```

| Module | Unit tests | Failures / errors |
| --- | ---: | --- |
| ingestion-service | 31 | 0 / 0 |
| indexing-service | 38 | 0 / 0 |
| search-service | 30 | 0 / 0 |
| control-module | 36 | 0 / 0 |
| reference-tools | 11 | 0 / 0 |
| worker | 3 | 0 / 0 |

All 149 unit tests passed. The additional packaged integration test passed: `PackagedWorkerIT` starts one JAR sequentially as Ingestion, Indexing and Search using the same data directory, executes actual ingest/index/search requests, checks process/response identity and artifact equality, then starts all three roles together. All child processes are terminated after the run. The readiness endpoint correctly remains 503.

The final local build's SHA-256 was `21eca78c504acf3582613dbb6118d2db73d6dc2a882898752fc567e1a1a2a5d3`. A future rebuild may have a different archive hash; compare the deployed bytes within an experiment, not this historical build hash alone.

Raw Surefire/Failsafe reports are under each module's ignored `target/`. The retained final smoke run is `worker/target/worker-smoke-evidence/88fbc9e8-c83f-4537-b15f-047c44fd8bfa/report.json`, alongside role JSONL/stderr logs and configuration snapshots. It is generated evidence, not a checked-in fixture or lab benchmark.

## PowerShell and deployment checks

Parsed all five worker/inventory scripts without syntax errors. Executed the following workflow with an isolated temporary configuration using ephemeral ports:

1. Validate configuration with the packaged JAR.
2. Produce a portable node bundle in a directory containing spaces; reset its storage path to relative `data`.
3. Start all three roles using the copied launcher/JAR and check matching PID/boot identity through admin HTTP liveness.
4. Confirm readiness is 503 and a duplicate start is refused while the existing worker remains alive.
5. Stop only the recorded process, restart from the same directory and stop again.
6. Collect actual local inventory labeled `LOCAL-DEV`, not H1/H2/H3.

Final raw evidence is under `data/worker-launcher-smoke/bd9664bf77c04c448587792bec3b0c9b/report.json`. Both launched processes exited. The smoke harness used only processes created for this check; no unrelated Java service was stopped. The real host inventory table remains unfilled because physical laboratory identities have not been verified.

## Pending acceptance

- Confirm hardware/OS/IP/clock/network inventory on H1/H2/H3 and agree the fallback profile when only two are available.
- Copy the same artifact to actual machines and record a physical host-to-role operation matrix without recompilation.
- Replace local document/index access through the worker's role factory and shared-resource lifecycle when implementing coordination and both distributed backends.
- Implement authoritative attempt/generation tracing and generation-aware readiness before discovery/gateway registration.
- Prove the required simultaneous service instances and cross-host data access for each architecture during distributed validation; then run matched performance/fault experiments.

No distributed completion or final architecture recommendation is inferred from this bootstrap validation.
