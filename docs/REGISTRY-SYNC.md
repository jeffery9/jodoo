# Cross-Worker Registry Generation Synchronization

> Internal technical document describing how multiple jodoo worker nodes deployed across VMs converge on the same `Registry` generation after an online declarative model evolution (for example, a module upgrade). All claims are grounded in `src/jodoo/core/runtime/RegistrySync.java`, `RegistryJournal.java`, `RegistrySignal.java`, `PollRegistrySignal.java`, `PgRegistrySignal.java`, `src/jodoo/core/meta/DeclarativeModelDefCodec.java`, `src/jodoo/core/RegistryManager.java` and `host/`. Project invariants and verification entry points remain authoritative in `AGENTS.md`.

## 1. Scope and Positioning

A single JVM runs one `RegistryManager` whose `AtomicReference<Registry>` publishes immutable generations; its `http` (`JodooServer`) and `cron` (`WorkerPool`) roles already share that manager, so in-process workers see a new generation on their next `Env` creation. In a multi-VM deployment, each VM runs one or more `./run-server.sh` processes, and **each JVM owns its own `RegistryManager`**. Without a coordination layer, a `define_model` / `add_field` / `ir.model` write / module install on one VM stays local while workers on other VMs continue serving their older generation.

`RegistrySync` closes that gap with two layers over the shared database:

| Layer | jodoo mechanism | Role |
| :--- | :--- | :--- |
| Durable signal and snapshot | `jodoo.registry_log` (`RegistryJournal`), append-only via the shared `Store` | Source of truth: global monotonic generation + full declarative `ModelDef` snapshot |
| Wakeup hint (optional push) | `RegistrySignal` → `PollRegistrySignal` or `PgRegistrySignal` (PostgreSQL `LISTEN/NOTIFY`) | Low-latency cross-VM wakeup; the payload carries only `<generation>:<node>`, never schema data |
| Safety net | `RegistrySync` periodic poll at `registry.syncPollIntervalMillis` | Guarantees convergence even if a notification is lost or the push channel is unavailable |

| Concern | Single JVM (`WorkerPool`) | Multi-VM (`RegistrySync`) |
| :--- | :--- | :--- |
| Registry owner | One `RegistryManager` shared by roles | One `RegistryManager` per JVM |
| Propagation | `AtomicReference` visibility | Journal + optional PG `LISTEN/NOTIFY` wakeup + poll |
| Generation space | Local counter | Global monotonic journal generation |
| Replicated content | Full `Registry` including Java methods | Declarative `ModelDef` metadata only |
| In-flight `Env` | Pinned to old generation | Pinned to old generation (unchanged) |

Sync is **opt-in** via `registry.syncEnabled` (default `false`) and requires all VMs to share the same `Store` backend and identical `baseDefs` (same code build). Java method layers live in `baseDefs` and are never serialized.

### 1.1 Comparison with Odoo's database signaling

Inspection of Odoo 19 source clarifies a common misconception: **registry reload is driven by a durable database signaling table polled by each process, not by PostgreSQL `NOTIFY` carrying registry payloads.**

| Odoo 19 mechanism | Source evidence | jodoo counterpart |
| :--- | :--- | :--- |
| `orm_signaling_registry` insert-only table; `signal_changes()` inserts a row, `check_signaling()` compares `max(id)` and calls `Registry.new(db_name)` | `odoo/orm/registry.py:1036-1140` (comment at `:1048-1050` explains the switch from sequences to insert-only tables for logical replication); `odoo/service/model.py:118,134,240`; `odoo/http.py:2277`; `odoo/service/server.py:1010`; `odoo/addons/base/models/ir_cron.py:235,677` | `jodoo.registry_log` append-only rows; `RegistrySync.sync()` compares `journal.head()` with `trackedHead` and calls `RegistryManager.applySynced(gen, defs)` |
| `LISTEN cron_trigger` + `SELECT pg_notify('cron_trigger', dbname)` to wake cron workers; `imbus` channel for bus/WebSocket messages | `odoo/service/server.py:528-540,1466-1470`; `odoo/addons/base/models/ir_cron.py:40-41,789-800`; `odoo/addons/bus/models/bus.py:28-29,146` | `PgRegistrySignal` (`LISTEN jodoo_registry` + `SELECT pg_notify(?, ?)`) as a wakeup hint on top of the same durable journal |

The architectural principle is shared: **PostgreSQL is the coordination bus across VMs/processes, and the durable database state is authoritative**. jodoo's journal is strictly richer than Odoo's counter because each row carries a complete declarative snapshot, so followers do not need to rebuild `ModelDef`s from `ir.model` / `ir.model.fields` rows; the trade-off is larger journal rows on each evolution.

## 2. Components

### 2.1 Declarative codec (`jodoo.core.meta.DeclarativeModelDefCodec`)

Pure JSON codec (no `Store` access) for the declarative part of `ModelDef`: `module`, `name`, `inherit`, `recName`, `recNamesSearch`, `abstractModel`, `delegates`, `fields` (all `FieldDef` attributes including `compute`/`depends`/`ondelete`/`selection`/`default`), and `constraints`. `ModelDef.methods` is intentionally dropped. `encode(List<ModelDef>)` produces a JSON array string; `decode` validates the payload and reconstructs `ModelDef` instances via `ModelDef.define` / `FieldDef.of` / `FieldType.parse` / `OnDelete.parse`.

### 2.2 Journal (`jodoo.core.runtime.RegistryJournal`)

Store-backed changelog in the `jodoo.registry_log` namespace (infrastructure rows, no `ModelDef`/DDL). Each row is keyed by the allocated global generation and stores `{generation, node, timestamp, defs}` where `defs` is a full declarative snapshot encoded by the codec. API: `head()`, `entry(long)`, `entriesAfter(long)`, `publish(String node, List<ModelDef> defs, long minGeneration)`. `publish` computes `max(head, minGeneration - 1) + 1` so a local generation never moves backwards, and encodes the payload before allocating a generation so a codec failure leaves the journal unchanged. `synchronized` on the journal instance serializes concurrent publishers in one JVM; cross-JVM atomicity is delegated to the `Store` backend.

### 2.3 Wakeup channel (`jodoo.core.runtime.RegistrySignal`)

Narrow interface with `channel()`, `mode()`, `publish(long generation, String node)`, `listen(Consumer<Notification>)`, `push()`, `stats()`, and `close()`. A `Notification` is a `(generation, node, timestamp)` hint, never a schema payload.

| Implementation | Mode | Behavior |
| :--- | :--- | :--- |
| `PollRegistrySignal` | `poll` | No-op push bus; convergence relies on `RegistrySync` polling. Default, works with `MemoryStore`, `FileStore`, or `JdbcStore`. |
| `PgRegistrySignal` | `pg_notify` | PostgreSQL `LISTEN/NOTIFY` using only `java.sql.*` at compile time; `org.postgresql.PGConnection#getNotifications()` is loaded reflectively at runtime. A dedicated connection holds `LISTEN <channel>` and a daemon thread drains notifications every `registry.notifyPollMillis` (default `100`, range `10..5000`); `publish` opens a short-lived connection and executes `SELECT pg_notify(?, ?)` with `<generation>:<node>`. Connection failures trigger reconnect with exponential backoff up to `5000ms`. |

Channel names are restricted to `[a-z_][a-z0-9_]{0,62}` (PostgreSQL identifier rules), default `jodoo_registry`. The payload parser `PgRegistrySignal.parse` ignores malformed hints; `RegistrySync` always reconciles against `journal.head()`, so lost, duplicated, or stale notifications are harmless.

### 2.4 Coordinator (`jodoo.core.runtime.RegistrySync`)

`RegistrySync(manager, store, RegistrySyncConfig[, RegistrySignal])` installs a `RegistryManager.onGeneration` listener and owns a `trackedHead` cursor — the global generation from which this node's current declarative defs were derived (initially `0`).

- **Local publish**: `RegistryManager` publishes a local generation (from `/admin add_field`, `ir.model` mutations, `addDeclaration`, module install, etc.) and calls the listener. The listener reads `head = journal.head()`, computes `merged = mergeUnique(remoteSnapshot(head), manager.declarativeDefs())` when `head > trackedHead`, appends the snapshot via `journal.publish(nodeId, merged, manager.generation())`, realigns the local manager with `applySynced(gen, merged)`, sets `trackedHead = gen`, and emits `signal.publish(gen, nodeId)`. A signal failure is recorded in `lastSignalError` but never fails the durable journal commit or local generation.
- **Wakeup / follower catch-up**: `signal.listen(this::onSignal)` schedules a coalesced `sync()` on the sync executor. `sync()` reads `journal.entriesAfter(trackedHead)` up to `journal.head()` and calls `manager.applySynced(entry.generation(), entry.defs())` for each newer generation, updating `trackedHead`. `applySynced` does **not** fire local generation listeners, so replication cannot loop. A corrupt payload is caught, recorded in `lastError`, and leaves the local generation unchanged.
- **Lifecycle**: `start()` optionally calls `sync()` (`registry.syncOnStart`, default `true`), creates the scheduler at `registry.syncPollIntervalMillis`, and subscribes to the signal bus; `stop()` closes the signal, cancels wakeups, and shuts the scheduler down. `stats()` and `/admin registry_sync_status` expose `nodeId`, `enabled`, `state`, `pollIntervalMillis`, `notifyMode`, `signal`, `generation`, `head`, `applied`, `published`, `conflicts`, `signalsPublished`, `signalsReceived`, `lastError`, `lastSignalError`; `/admin registry_sync_now` triggers one immediate `sync()` and reports `appliedNow`.

`RegistryManager` gained two narrow hooks: `onGeneration(Consumer<Registry>)` (listener notification after every local publish, including rollbacks) and `applySynced(long generation, List<ModelDef> declarativeDefs)` (atomic, listener-free publication that ignores stale generations). `WorkerSupervisor` accepts an optional `RegistrySync` and starts it before the HTTP/cron roles and stops it after they drain. `RpcServer` accepts the optional coordinator and routes the two `/admin` actions to it.

## 3. Protocol Properties

1. **Global monotonic generation**: every journal entry increments `head`; a node's local generation is realigned to the published global generation, and `applySynced` refuses to move a generation backwards.
2. **Generation pinning preserved** (invariant 2): `applySynced` replaces the `AtomicReference<Registry>` with a newly composed immutable `Registry`; in-flight `Env` objects keep their old reference until completion.
3. **Conflict resolution**: when a node mutates locally while `head > trackedHead`, it merges the latest remote snapshot with its local declarations (local wins on identical declaration slots, remote declarations retained first in load order), publishes one new generation, and increments `conflicts`. Peers converge on the next signal or poll cycle.
4. **Declarative-only replication**: Java `Method` layers are node-local; all VMs must deploy the same `baseDefs`. A dynamic `addMethod` on one node is not visible on peers.
5. **Hint-only signaling**: `pg_notify` carries at most `32` bytes of `<generation>:<node>`; no schema JSON travels over the notification channel. Polling is a correctness fallback, not merely a performance optimization.

## 4. Multi-VM Deployment

### 4.1 PostgreSQL (cross-VM, push + poll)

Every VM runs the same jodoo build with a PostgreSQL JDBC driver on the runtime classpath (the driver is **not** bundled; jodoo compiles against standard `java.sql.*` only):

```bash
export JODOO_JDBC_USER=odoo
export JODOO_JDBC_PASSWORD=secret
# VM A
./run-server.sh --jdbc-url jdbc:postgresql://db:5432/jodoo \
  --set registry.syncEnabled=true --set registry.nodeId=vm-a \
  --set registry.notifyMode=pg_notify --set server.port=8069
# VM B
./run-server.sh --jdbc-url jdbc:postgresql://db:5432/jodoo \
  --set registry.syncEnabled=true --set registry.nodeId=vm-b \
  --set registry.notifyMode=pg_notify --set server.port=8069
```

`host/JodooServerMain` composes a `ConnectionPool` → `JdbcStore` (shared `jodoo_record` / `jodoo_seq` tables) and a `PgRegistrySignal` bound to the same pool. A module upgrade or `POST /admin {"action":"add_field",...}` on VM A commits a journal snapshot and emits `pg_notify('jodoo_registry', '<gen>:vm-a')`; VM B's `LISTEN` connection wakes it immediately, reads the snapshot from `jodoo.registry_log`, and publishes the new generation to its local `http`/`cron` workers. `registry.notifyMode=pg_notify` without `--jdbc-url` / `JODOO_JDBC_URL` fails fast at startup.

### 4.2 Local multi-process demo (poll-only, pure JDK)

Without an external JDBC driver, `host/FileStore.java` (`--store-dir <dir>`) shares per-model JSON files across OS processes with `FileChannel.lock()` and mtime/size-validated read caching:

```bash
./run-server.sh --store-dir /tmp/jodoo-store --set registry.syncEnabled=true \
  --set registry.nodeId=node-a --set server.port=8069
./run-server.sh --store-dir /tmp/jodoo-store --set registry.syncEnabled=true \
  --set registry.nodeId=node-b --set server.port=8070
```

An evolution on node A is published to the journal; node B's poll loop applies it and `/admin get_fields` reports the new field at the same generation.

## 5. Configuration

Six keys extend the 29-key `JodooConfig` schema (precedence `defaults → file → JODOO_* env → -D / --set`): `registry.syncEnabled` (default `false`), `registry.syncPollIntervalMillis` (default `500`, range `50..60000`), `registry.nodeId` (default `registry-<UUID>`), `registry.notifyMode` (`poll` | `pg_notify`, default `poll`), `registry.notifyChannel` (default `jodoo_registry`), `registry.notifyPollMillis` (default `100`, range `10..5000`). JDBC credentials are supplied via `--jdbc-url`/`--jdbc-user`/`--jdbc-password` or `JODOO_JDBC_URL`/`JODOO_JDBC_USER`/`JODOO_JDBC_PASSWORD` and are deliberately excluded from `JodooConfig.toProperties()`. See [CONFIGURATION.md](./CONFIGURATION.md).

## 6. Boundaries

1. **Shared Store required**: nodes with independent `MemoryStore` instances do not synchronize; cross-process atomicity of `publish` is bounded by the `Store` backend (`FileStore` uses OS file locks; `JdbcStore.nextId` / `put` are per-JVM synchronized and do not issue `SELECT ... FOR UPDATE` across processes).
2. **PostgreSQL driver at runtime for `pg_notify`**: `PgRegistrySignal` has zero compile-time third-party dependencies, but `LISTEN/NOTIFY` requires a PostgreSQL JDBC driver on the classpath at runtime. Without it, `registry.notifyMode=pg_notify` cannot drain notifications; use `poll` mode instead.
3. **No Java method replication**: method bodies are in-process Java functions; they cannot be serialized into `ir.model`, `jodoo.registry_log`, or JSON.
4. **Snapshot-level conflict merge**: concurrent schema evolution on two VMs is merged by declaration order rather than a distributed transaction or CRDT; conflicting field types still fail composition on the losing node.
5. **Convergence latency**: with `pg_notify`, followers wake within roughly one `registry.notifyPollMillis` plus one `sync()`; with `poll` or after a lost notification, convergence is bounded by `registry.syncPollIntervalMillis` or one `/admin registry_sync_now` call.
6. **No ACL or encryption**: the journal and notification channel carry no authentication or encryption beyond the underlying `Store` / PostgreSQL connection.

## 7. Verification and Code Index

| Artifact | Role |
| :--- | :--- |
| `src/jodoo/core/meta/DeclarativeModelDefCodec.java` | Declarative `ModelDef` JSON codec |
| `src/jodoo/core/runtime/RegistryJournal.java` | Store-backed append-only changelog |
| `src/jodoo/core/runtime/RegistrySignal.java`, `PollRegistrySignal.java`, `PgRegistrySignal.java` | Wakeup contract, poll-only no-op bus, PostgreSQL `LISTEN/NOTIFY` bus |
| `src/jodoo/core/runtime/RegistrySync.java` | Local publish hook, signal-driven coalesced wakeup, follower polling, conflict merge, admin actions |
| `src/jodoo/core/config/RegistrySyncConfig.java` | Immutable sync and notify settings with validated builder |
| `src/jodoo/core/RegistryManager.java` | `onGeneration` and `applySynced` hooks |
| `src/jodoo/core/RpcServer.java`, `src/jodoo/core/runtime/WorkerSupervisor.java` | `/admin` actions and lifecycle coordination |
| `host/JodooServerMain.java`, `host/FileStore.java` | Multi-VM startup entry, JDBC and pure-JDK shared store adapters |
| `features/registry_sync.feature`, `features/configuration.feature` | 15 + 16 Gherkin behavioral scenarios |
| `test/jodoo/core/bdd/RegistrySyncBddTest.java`, `test/jodoo/core/bdd/ConfigurationBddTest.java` | 1:1 implementation of the scenarios |
| `test/jodoo/core/runtime/RegistrySyncTest.java`, `test/jodoo/core/runtime/PgRegistrySignalTest.java`, `test/jodoo/core/meta/DeclarativeModelDefCodecTest.java` | Journal, coordinator, signal bus, config and codec unit tests |

Full gate: `./run-tests.sh` → **415 PASS / 0 FAIL** (76 production classes, 47 registered test classes, 20 `.feature` specifications).
