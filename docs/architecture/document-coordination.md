# Common document and task protocol

## Scope

This opt-in layer is shared by the planned SQLite snapshot and Hazelcast generation backends. It produces confirmed raw documents and immutable per-revision index segments. It does not publish or serve a search generation yet. The inherited local services and Control remain available for regression and are not removed.

A node without `cluster.config` retains the local baseline. With that property enabled, Ingestion and Indexing consume shared tasks; Search returns 503 until a generation backend is implemented. Do not mix the inherited Control/local SQLite mutation flow with the coordinated object directories.

## Authority and identity

Consul is the authority for task state, document/segment manifests, immutable attempt history and confirmation receipts. A task is identified by `(kind, numeric book_id, exact raw-source revision)`. The revision is SHA-256 of exact source bytes, checked before parsing. Indexing uses the pinned Java BookParser, HeaderParser and Tokenizer. A metadata-only source change is a new revision even when the parsed body hash is unchanged.

Task records contain state, cumulative attempt, explicit resume-cycle boundary, owner worker/boot ID, random attempt token, session and error. The automatic budget is three attempts per cycle. Explicit resume applies only to terminal failure, preserves previous attempts and appends a resume event. Completed task submission is idempotent and does not enqueue another Indexing task. A different source URL for the same task identity is rejected instead of silently changing its input.

The worker creates a TTL 15-second session and renews it every three seconds. Session checks are explicitly empty: this protocol uses worker renewal rather than inheriting an unrelated agent health check. Lock delay is explicitly zero. Expiry is not an exact 15-second recovery deadline; scheduling, networking and Consul affect takeover. Renew uncertainty prevents local confirmation and the authoritative transaction still checks ownership.

## Claim and commit transactions

1. Read the task consistently. Ignore completed/terminal tasks and tasks still locked by a session.
2. Atomically check its ModifyIndex, lock it with the session, increment the attempt and write an immutable attempt-start record. A takeover also records the expired attempt. A concurrent claimant loses the transaction.
3. Write outputs under immutable keys containing artifact kind, book ID, revision, attempt token and content checksum. Partial files have separate names and cannot be served by the artifact API.
4. Choose holders with rendezvous hashing over the artifact key and configured host IDs. A failed preferred holder can be replaced by another configured holder. PUT, then independently GET and verify SHA-256/size for each copy. All transfers have bounded bytes and a deadline covering the response body, including a stalled transfer.
5. In one Consul transaction, check the owning session and task index, create the authoritative manifest and receipt, unlock the task as completed and record the confirmed attempt. Document confirmation also creates the pending Indexing task in that same transaction. Segment confirmation checks the confirmed input document version/body hash.

An expired worker may leave complete but unreferenced files. It cannot confirm them using its stale session/index/token. These files never enter the authoritative document/segment manifests. No garbage collector deletes them automatically yet. A lost HTTP response to a commit may leave the caller uncertain; subsequent reads of task state/history/receipts resolve the outcome. A failed follow-up cannot undo a successful transaction because the task index/session guard has changed.

Consul locks are cooperative authority for these clients, not protection against an administrator or arbitrary code directly overwriting KV. Internal object and coordinator APIs must remain on the trusted laboratory network; they are not public gateway routes. Use the configured token environment variable for ACL-enabled Consul. Secrets are not stored in node bundles.

## Replication and repair

RF is exactly two verified holders at initial confirmation, for raw documents and segments. Production `placement=physical` requires distinct configured host IDs and distinct actual machine hostnames reported by the holders. Hostname checks do not replace the physical inventory: the laboratory must verify that the endpoints belong to distinct machines.

`placement=process-simulation` explicitly permits logical replicas on one physical machine for local tests. That mode is recorded in manifests/runtime evidence and cannot be passed to a coordinator expecting physical placement. It establishes no physical-node durability or availability claim. No automatic fallback changes production placement to simulation.

The bounded task executor periodically checks confirmed copies. With one verified survivor it writes/rereads a second eligible copy, then CAS-updates only holder metadata and appends a repair audit record. Artifact identity and the original confirmation receipt remain unchanged. A repair is not another document confirmation. Prepared repair records distinguish detection/preparation times; the successful `replica_repaired` event is observed after the authority update. External fault timestamps are still needed to bound the actual one-copy window.

With no verified survivor, repair reports degradation and does not invent a copy or mark work newly confirmed. Two simultaneous losses may exceed RF=2. A Consul outage can stop new claims/commits while already stored objects remain readable through known holders. This is separate from index-generation availability, which is not implemented here.

Artifacts are written to a temporary file, file-forced, atomically renamed and reread. The filesystem must support atomic rename. Interrupted temporary files remain invisible. This is not a tested power-loss guarantee for every filesystem/controller; physical failure tests and storage inventory remain required.

## Segment contract for both backends

Segment bytes are UTF-8 compact JSON with sorted object/term keys, explicit null metadata and a trailing LF. They contain `schema_version`, `contract`, `book_id`, `revision`, `body_sha256`, title, author, normalized author, normalized language, null year and the complete term-frequency map. Segment bytes are checksummed separately from raw/body identity.

Each revision has its own confirmed segment. Replacing a book does not edit the previous segment. Future generation manifests must select exactly one revision per book; the publisher must not treat every confirmed segment as another book. Neither backend may mutate a served generation while consuming newly confirmed segments. Preserve the existing corpus/query/generation contracts and build the intermediate-state oracle adapter before distributed correctness/benchmark work.

## Observation and migration boundaries

`preparedAt`/`confirmation_prepared_at` are worker timestamps before the authority transaction, not the exact Consul commit time. The receipt's KV ModifyIndex identifies the committed transaction. `task_confirmed` is emitted after a successful transaction response. Export timestamps are observation times, not retroactive exact commit timestamps. Freshness tooling must use a declared confirmation observation, retain the coordination index and account for measured clock offset.

`submit-corpus-tasks.ps1` records client submission acknowledgments; these do not prove RF or segment completion. `export-coordination.ps1` takes one consistent prefix read, writes the authority records and decoded confirmations, and can save a Consul snapshot. Keep exports on a host outside the worker/fault target. During later fault campaigns, collect confirmations continuously and preserve pre/post snapshots; a one-off export does not establish a continuous acknowledgment ledger.

Control's submission, shared status, bounded retries and explicit resume now have coordinated equivalents. The inherited Control, `control.db` format and its API remain retained: do not claim drop-in API compatibility or retire them until the generation/publisher, discovery and end-to-end migration are validated. Static holder endpoints are intentional for this layer; automatic holder/service membership belongs to discovery work.

References: [Consul transactions](https://developer.hashicorp.com/consul/api-docs/txn), [sessions](https://developer.hashicorp.com/consul/api-docs/session), [session semantics](https://developer.hashicorp.com/consul/docs/automate/session).
