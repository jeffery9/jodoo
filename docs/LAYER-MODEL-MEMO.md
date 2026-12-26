# Technical Memorandum: jodoo Deployment Layer Model

Status: terminology contract and target model. It defines the unit of distribution and horizontal scaling for all documentation, marketing and FDE material. It is not a claim that every layer is fully wired in the current implementation; §6 records the verified gap. Paths are relative to the repository root `jodoo/`. Terminology follows the glossary in `AGENTS.md` and `docs/ARCHITECTURE.md` §0.

---

## 1. Logic Abstraction and ADR

### ADR-1: Fix the unit of distribution

- **Intent**: "horizontal scaling" and "cross-VM / multi-VM" must name what is actually being scaled. The unit is the database ENV, not the host, the virtual machine, or the JVM process.
- **Current implementation**: isolation per database is a `DatabaseManager.Holder` holding its own `Store`, `RegistryManager`, `ModuleManager`, `AclService` and `RpcServer` (`src/jodoo/core/http/DatabaseManager.java:25-27`, `host/JodooServerMain.java:241-268`, `AGENTS.md:180`). Generation convergence is currently installed once per JVM on the top-level `manager`/`store` (`host/JodooServerMain.java:182-183`).
- **Decision**: treat ENV as the basic unit of distribution and horizontal scaling; describe convergence, isolation and consistency at ENV level, and disclose the §6 gap whenever current behaviour is quoted.

### ADR-2: Separate the four physical/logical layers

- **Intent**: one host Node can run many VMs; one VM can run many JVMs; one JVM can run many database ENVs.
- **Current implementation**: `docs/REGISTRY-SYNC.md:7` states "each VM runs one or more `./run-server.sh` processes, and each JVM owns its own `RegistryManager`"; `DatabaseManager` keeps a `ConcurrentHashMap<String, Holder>` of databases (`src/jodoo/core/http/DatabaseManager.java:37`). `jodoo.properties.example:31-35` exposes `server.dbName`, `server.dbFilter`, `server.dbList` and `database.maxDatabases`.
- **Decision**: VM is a virtualization layer, not a synonym for host or node. `registry.nodeId` identifies a JVM-level sync node, not a host Node (`docs/REGISTRY-SYNC.md:86-93,103-106`).

### ADR-3: Name the layers above and below ENV

- **Intent**: without a cluster layer and a store/transaction layer, "cross-node" has no boundary and "distributed transaction" is easy to imply.
- **Current implementation**: cross-node coordination uses a shared `Store`, `jodoo.registry_log` and optional PostgreSQL `LISTEN/NOTIFY` (`docs/REGISTRY-SYNC.md:13-15,25,96,117`); `Env` is pinned to one `Registry` generation and owns undo log plus `Store.Tx` (`src/jodoo/core/orm/Env.java:37,44-45,62-63`).
- **Decision**: record deployment/cluster above host Node, Registry generation above ENV, and Store/transaction below ENV; keep roles, identity and build consistency as cross-cutting concerns.

---

## 2. Layer Stack

```
deployment / cluster      shared PostgreSQL, jodoo.registry_log, pg_notify channel
  host Node (physical)
    VM (virtual machine)
      JVM process (./run-server.sh)
        [cross-cut] WorkerSupervisor -> http(JodooServer) / cron(WorkerPool -> threads -> JobQueue)
        database context  = DatabaseManager.Holder
                            Store + RegistryManager + ModuleManager + AclService + RpcServer per db
          Registry generation   immutable, AtomicReference publish, global monotonic convergence
            ENV                 pinned to one generation; undo log + Store.Tx; CallContext/AclService
              [below]  Store backend: MemoryStore / FileStore / JdbcStore + ConnectionPool + Cursor -> rows
```

Six layers: deployment/cluster, host Node, VM, JVM process, database context, ENV (with Registry generation as the state axis inside a database context and the Store backend as the physical base). Three cross-cutting concerns: roles/concurrency, identity/tenancy, build/generation consistency.

---

## 3. Layer Definitions and Evidence

| Layer | Code anchor | Scope and isolation | Evidence |
| :--- | :--- | :--- | :--- |
| deployment / cluster | `RegistrySync`, `RegistryJournal`, `PgRegistrySignal` | Shared `Store` and journal define the convergence domain; `dbfilter`/`dbList` route requests | `docs/REGISTRY-SYNC.md:13-15,25,96,117`, `jodoo.properties.example:31-35` |
| host Node | physical machine | May host many VMs; benchmark scope currently one host | `docs/BENCHMARK.md:418` |
| VM | virtual machine on a host | Each VM runs the same jodoo build and one or more server processes | `docs/REGISTRY-SYNC.md:7,81-93` |
| JVM process | `./run-server.sh`, `host.JodooServerMain` | One `RegistryManager`, one `registry.nodeId`, one `WorkerSupervisor` | `host/JodooServerMain.java:179-198`, `docs/REGISTRY-SYNC.md:19` |
| database context | `DatabaseManager.Holder` | Isolated `Store`/`RegistryManager`/`ModuleManager`/`AclService`/`RpcServer` per database | `src/jodoo/core/http/DatabaseManager.java:25-27`, `features/multi_database.feature:8-12` |
| Registry generation | `Registry`, `RegistryManager`, `RegistrySync` | Immutable schema generation; global monotonic journal generation; `Env` pinned to one generation | `src/jodoo/core/orm/Env.java:37,44`, `src/jodoo/core/runtime/RegistrySync.java:22-26,79-89` |
| ENV | `jodoo.core.orm.Env` | Transaction/request context: undo log, `Store.Tx`, identity via `CallContext`/`AclService` | `src/jodoo/core/orm/Env.java:40,44-45,62-63,328-353` |
| Store / transaction | `Store.Tx`, `Cursor`, `ConnectionPool`, `JdbcStore` | Physical shared base; `FOR NO KEY UPDATE SKIP LOCKED` for cross-process row locks | `src/jodoo/core/store/Store.java:208-213`, `src/jodoo/core/store/JdbcStore.java:121` |

---

## 4. Side-Effect and Impact Table

Downstream effects of changing one layer. Used before any documentation, marketing or FDE claim about scaling.

| Action | Layer | Data / state effect | Downstream impact |
| :--- | :--- | :--- | :--- |
| Publish a `Registry` generation | generation | Append a declarative `ModelDef` snapshot to `jodoo.registry_log`; optional `pg_notify('jodoo_registry', '<gen>:<node>')` | Followers wake or poll, read the snapshot, call `RegistryManager.applySynced`; in-flight `Env` instances keep the old generation (`docs/REGISTRY-SYNC.md:13-15,96,20-23`, `src/jodoo/core/runtime/RegistrySync.java:79-89`) |
| Create a database | database context | New `DatabaseCatalog` entry plus isolated `Holder` with its own `Store`/`RegistryManager`/`ModuleManager`/`AclService`/`RpcServer` | `/web/database/*` and `db` routing expose it; pinned and non-pinned databases compose differently (`host/JodooServerMain.java:245-268`, `AGENTS.md:180`) |
| Add a JVM on the same VM | JVM process | New local `RegistryManager`, new `registry.nodeId`, own `http`/`cron` roles | Converges only when `registry.syncEnabled=true` and the `Store` is shared; `--store-dir` supports a local multi-process demo (`docs/REGISTRY-SYNC.md:98-109`) |
| Add a VM or host Node | cluster | New deployment node in the shared coordination domain | Requires identical `baseDefs` and a shared `Store` backend; method layers are node-local (`docs/REGISTRY-SYNC.md:25,74,117-120`) |
| Raise `WorkerPool.instances` | JVM process (cross-cut) | More in-JVM worker threads sharing one lease queue | No new node, no new `RegistryManager`, no cross-node capacity (`AGENTS.md:172`, `docs/CONCURRENCY-AND-SCALING.md:94`) |
| Raise `database.maxDatabases` | database context | More isolated Holders allowed | More ENV-level isolation units; does not by itself enable generation sync per Holder (`jodoo.properties.example:35`, `host/JodooServerMain.java:265-266`) |

---

## 5. Interface Contracts

Anchors for secondary development and for correct terminology in downstream material. Signatures match the current source.

| Interface | Signature / entry | Input | Output / effect | Constraint |
| :--- | :--- | :--- | :--- | :--- |
| Database holder | `DatabaseManager.Holder(String name, Store store, RegistryManager manager, ModuleManager modules, AclService acl, RpcServer rpc)` | name plus the five isolated components | One runtime per database | No shared `RegistryManager` or `Store` (`src/jodoo/core/http/DatabaseManager.java:25-27`) |
| Env construction | `Env(Registry reg, Store store)`, `Env(Registry reg, Store store, int uid)`, `Env(Registry reg, Store store, int uid, AccessControl acl)` | registry generation, store, uid, optional ACL | Transaction context with `withUser`, `withAcl`, `sudo`, `withContext` views | Pinned to one generation (`src/jodoo/core/orm/Env.java:328-353`) |
| Generation sync | `RegistrySync(RegistryManager manager, Store store, RegistrySyncConfig config[, RegistrySignal signal])` | local manager, shared store, config, signal bus | `manager.onGeneration` hook, `RegistryJournal(store)`, `nodeId()` | All arguments required; `registry.syncEnabled` default `false` (`src/jodoo/core/runtime/RegistrySync.java:52-67`, `docs/REGISTRY-SYNC.md:25`) |
| Store transaction | `Store.Tx extends AutoCloseable { void commit(); }` | bound to `Env` undo-log boundary | commit or close/rollback | `Env` owns the transaction boundary (`src/jodoo/core/store/Store.java:208-213`, `AGENTS.md` §3 invariant 9) |
| Startup entry | `./run-server.sh --jdbc-url <url> / --store-dir <dir> --set registry.syncEnabled=true --set registry.nodeId=<id>` | config flags | JVM process with optional sync | `pg_notify` needs `--jdbc-url` and a PostgreSQL JDBC driver at runtime (`docs/REGISTRY-SYNC.md:86-96,118`) |

---

## 6. Architecture Constraints and Verified Gap

| Constraint | Evidence |
| :--- | :--- |
| "database ENV" in this memo maps to `DatabaseManager.Holder`; `jodoo.core.orm.Env` is the transaction/request context inside it. Do not collapse the two names | `src/jodoo/core/http/DatabaseManager.java:25-27`, `src/jodoo/core/orm/Env.java:37` |
| "host Node" is not `registry.nodeId`; the latter identifies a JVM-level sync node (`vm-a`, `node-a`) | `docs/REGISTRY-SYNC.md:86-93,103-106`, `src/jodoo/core/runtime/RegistrySync.java:74` |
| **Gap**: generation sync is constructed once per JVM on the top-level `manager`/`store`; non-pinned database Holders pass `null` for the sync argument of `RpcServer`. Today ENV is the isolation unit, while the JVM-level `RegistryManager` plus shared `Store` is the convergence unit | `host/JodooServerMain.java:182-183,265-266` |
| Conflict resolution is snapshot-level merge, not a distributed transaction or CRDT; Java method layers are never replicated; identical `baseDefs` required | `docs/REGISTRY-SYNC.md:25,74,117-120` |
| `WorkerPool` instances are JVM threads, not OS processes; `com.sun.net.httpserver` is the HTTP transport ceiling | `AGENTS.md:172`, `docs/CONCURRENCY-AND-SCALING.md:77,94` |
| Benchmark was single-host with a single sequential client and no concurrency; no cross-node performance measurement exists | `docs/BENCHMARK.md:414,418` |
| Opt-in defaults: `registry.syncEnabled=false`, `ai.enabled=false`, `bus.enabled=false`, `server.authMode=none` | `docs/REGISTRY-SYNC.md:25`, `AGENTS.md:176,181-183` |

---

## 7. Usage Rules for Documents and Marketing

1. State ENV as the basic unit of distribution and horizontal scaling; do not count VMs, JVMs or `WorkerPool` threads as scale units.
2. Keep the four-level physical stack (host Node / VM / JVM / database ENV) plus the cluster layer above and the Store/transaction layer below when describing topology.
3. Name `Registry` generation as the state that converges across nodes; name shared `Store` as the coordination base; never imply distributed transactions.
4. Disclose the §6 sync gap, opt-in flags and benchmark conditions in any P1 asset (parallel/concurrent execution, built-in agent, cross-node scale, extreme performance and the AI-era argument).
5. Reconcile against this memo before editing `marketing/PLAN.md:33`, `docs/REGISTRY-SYNC.md:17-25` or `marketing/jodoo-features.html:296`; the older "VM = host" wording is a layer mistake, not just a synonym.
6. Evidence standard: any new claim must cite a source path and line number, must not conflict with `AGENTS.md` §3 invariants, and must report `AGENTS.md` §5 boundaries faithfully (`docs/README.md` §5).

---

## 8. Traceability Map

Direct evidence: `src/jodoo/core/http/DatabaseManager.java`, `src/jodoo/core/runtime/RegistrySync.java`, `src/jodoo/core/orm/Env.java`, `src/jodoo/core/store/Store.java`, `src/jodoo/core/store/JdbcStore.java`, `src/jodoo/core/worker/JobQueue.java`, `host/JodooServerMain.java`, `jodoo.properties.example`, `features/multi_database.feature`, `run-server.sh`.

Supportive evidence: `AGENTS.md` §3/§5, `docs/ARCHITECTURE.md` §0, `docs/REGISTRY-SYNC.md`, `docs/CONCURRENCY-AND-SCALING.md`, `docs/SERVER-AND-WORKER.md`, `docs/BENCHMARK.md`, `docs/README.md` §5, `marketing/PLAN.md`.
