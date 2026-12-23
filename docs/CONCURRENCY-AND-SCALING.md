# Concurrency, Worker Roles and Throughput Scaling

> This is an **internal technical document** describing jodoo's two first-class worker roles (`http` and `cron`), the lock-free `MemoryStore`, and the measured HTTP throughput characteristics. All claims are grounded in `src/jodoo/core/`; authoritative invariants and verification commands are in `AGENTS.md`. Paths and line numbers are relative to the repository root `jodoo/`.

## 1. Two Worker Roles

Odoo separates HTTP workers (`--workers`, threaded/gevent/prefork WSGI) from cron workers (`ir.cron` and background jobs). jodoo models the same separation explicitly through `WorkerRole` (`src/jodoo/core/runtime/WorkerRole.java:10-16`) with two kinds:

| Role | Implementation | Concurrency unit | Config flag |
| :--- | :--- | :--- | :--- |
| `http` | `JodooServer` (`src/jodoo/core/http/JodooServer.java:41-375`) | `acceptPool` (`workers` threads) + `dispatchPool` (`maxRequests` threads), gated by connection/request permits | `server.httpEnabled` |
| `cron` | `WorkerPool` / `Worker` (`src/jodoo/core/worker/WorkerPool.java:22-95`, `Worker.java:30-250`) | `instances` independent `Worker` objects, each with `maxWorkers` handler threads | `worker.enabled` |

`WorkerControl` (`src/jodoo/core/worker/WorkerControl.java:12-23`) extends `WorkerRole` with `kind() = "cron"` and provides the common control surface (`start`, `startPaused`, `pause`, `resume`, `stop`, `tick`, `register`, `queue`, `stats`) implemented by both `Worker` and `WorkerPool`. `JodooServer` implements `WorkerRole` with `kind() = "http"` (`JodooServer.java:118`) and accepts any `WorkerControl` in its constructor (`JodooServer.java:68`).

### 1.1 Supervisor and deployment modes

`WorkerSupervisor` (`src/jodoo/core/runtime/WorkerSupervisor.java:30-82`) builds the enabled roles from one `JodooConfig`:

- **HTTP-only**: `server.httpEnabled=true`, `worker.enabled=false` → only `JodooServer` exists; `stats()` has no `cron` entry.
- **Cron-only**: `server.httpEnabled=false`, `worker.enabled=true` → only `WorkerPool` exists; `http()` is `null`, and the pool is started/stopped directly.
- **Combined** (default): both roles exist; the cron pool is attached to `JodooServer` so HTTP admission owns its lifecycle (drain after in-flight requests) and `/admin` worker actions remain available (`WorkerSupervisor.java:39-68`).

`start()` / `stop()` are coordinated: when HTTP is enabled, `JodooServer.start()` starts the attached cron pool, and `JodooServer.stop()` drains HTTP first and then stops the pool; when HTTP is disabled, the supervisor drives cron directly. `/admin` action `worker_roles` returns `{"roles": ["http","cron"], "http": {...}, "cron": {...}}` on a combined deployment (`JodooServer.java:291-310`), and `{"roles": ["cron"], "cron": {...}}` on a standalone `WorkerAdmin` (`WorkerAdmin.java:11-30`).

### 1.2 Scaling formulas

| Dimension | Formula | Enforcement |
| :--- | :--- | :--- |
| HTTP in-flight requests | `min(maxRequests, maxConnections)` with fair permits | `Semaphore` gates in `JodooServer.serve` (`JodooServer.java:179-208`) |
| HTTP accept / dispatch threads | `workers` / `maxRequests` | Two bounded `ThreadPoolExecutor` instances (`JodooServer.java:75-83`) |
| Cron total job slots | `instances × maxWorkers` | Sum of per-`Worker` active counters; each member polls `maxWorkers - activeWorkers` |
| Cron per-kind slots | `maxPerKind` (global across instances) | `JobQueue.claim` counts `running` rows for every kind (`JobQueue.java:82-110`) |
| Cron distinct lease owners | `instances`, each `ownerId = <base>-<i>` | `WorkerPool` constructor (`WorkerPool.java:31-43`) |

All cron instances share **one** `JobQueue` (`WorkerPool.java:34, 40`), so `lease_epoch` fencing, singleton deduplication, exponential backoff, dead-lettering, and expired-lease reaping serialize exactly as in a single-worker deployment. `register(kind, handler)` propagates to every member (`WorkerPool.java:57-61`), so any worker can execute any job kind.

## 2. Lock-Free MemoryStore

Before this change `MemoryStore` held one `synchronized` monitor on every `get`, `put`, `ids`, `delete`, and `nextId`, serializing all HTTP request threads and worker threads on one lock. The current implementation (`src/jodoo/core/MemoryStore.java:19-55`) uses:

- `ConcurrentHashMap<String, ConcurrentHashMap<Integer, Map<String, Object>>> data`: one CHM table per model; reads of different models, and reads/writes of different rows, proceed concurrently.
- **Copy-on-write rows**: `put` stores `new LinkedHashMap<>(row)` and never mutates a published row; `get` returns `new LinkedHashMap<>(rec)` so `Env` can safely stage and undo row edits without leaking mutations into the store (`MemoryStore.java:25-37`).
- `ConcurrentHashMap<String, AtomicInteger> seq`: `nextId` uses `incrementAndGet`, while `put` uses `accumulateAndGet(id, Math::max)` so explicitly assigned IDs still advance the sequence (`MemoryStore.java:33-42`).
- `ids` returns `new ArrayList<>(table.keySet())`, a weakly consistent snapshot safe under concurrent mutation (`MemoryStore.java:45-48`).

**Semantics boundary**: atomicity is per-store-operation, not per-cross-row `Env` transaction. Two concurrent `Env` instances writing the same row use last-writer-wins; `JobQueue` serializes all worker state transitions separately, so `jodoo.job` rows remain consistent. This matches the previous fine-grained locking behavior (which also locked `get` and `put` separately) while removing the global contention point.

## 3. HTTP Admission and Optional Direct Dispatch

`ServerConfig` (`src/jodoo/core/http/ServerConfig.java:4-90`) defaults were tuned for concurrent throughput while keeping bounded admission:

| Parameter | Previous default | Current default | Reason |
| :--- | :--- | :--- | :--- |
| `maxRequests` | 16 | 32 | Doubles in-flight request permits and dispatch threads without excessive context switching |
| `workers` | `clamp(2, 32, 2×CPUs)` | unchanged | Accept-pool thread count; `clamp(4, 32, 2×CPUs)` |
| HTTP backlog | `0` (system default) | `maxConnections` (256) | Larger listen queue for connection bursts (`JodooServer.java:97-98`) |
| `directDispatch` | n/a | `false` | Opt-in high-throughput path |

`JodooServer` also publishes `kind`, `maxConnections`, `maxRequests`, `acceptThreads`, `dispatchThreads`, and `directDispatch` in `stats()` (`JodooServer.java:148-166`).

**Default path** (`directDispatch=false`): the accept worker reads the body, submits a `Callable<RpcServer.Reply>` to `dispatchPool`, and waits on `Future.get(requestTimeoutMillis)`. Waiting threads never occupy dispatch threads; `TimeoutException` returns `504` and cancels the future (soft cancellation).

**High-throughput path** (`directDispatch=true`): the accept worker executes the dispatch callable inline, eliminating the `FutureTask` allocation and one thread handoff per request (`JodooServer.java:224-239`). Admission permits, body limits, `/health/*` probes, and graceful drain remain in force; **per-request soft timeout (`504`) is disabled**, so hosts must rely on handler-level timeouts or `permitWaitMillis`. This mode is configured by `server.directDispatch=true` or `JODOO_SERVER_DIRECTDISPATCH=true`.

## 4. Measured Throughput (One-Off Microbenchmark)

Environment: macOS JDK 17.0.4.1, 18 logical CPUs, loopback HTTP/1.1 keep-alive raw sockets, `Fixtures.baseModels()`, `/jsonrpc` `search_count` payload (~90 bytes). 64 concurrent clients × 250 requests each after 640 warmup requests. Three alternating runs against the same machine; numbers are indicative magnitudes, not a production SLA.

| Configuration | Run 1 | Run 2 | Run 3 | Median |
| :--- | ---: | ---: | ---: | ---: |
| Previous `MemoryStore` (synchronized), `maxRequests=16` | 18,652 | 18,956 | 18,971 | **18,956 RPS** |
| Current lock-free store, `maxRequests=32`, default dispatch | 22,052 | 19,469 | 20,980 | **20,980 RPS** |
| Current + `directDispatch=true` | 20,220 | 23,277 | 21,367 | **21,367 RPS** |

Additional observations:
- In-process dispatch alone (`RpcServer.handleJsonRpc`, 18 threads) reaches ~95,000 RPS, so the HTTP transport (`com.sun.net.httpserver.HttpServer`) is the current ceiling, not metadata or `Env`.
- Raising `maxRequests` substantially beyond 32 or `workers` beyond 32 did **not** improve RPS on this workload; extra thread handoffs and context switches offset the additional parallelism. The defaults therefore stay bounded.
- The benchmark used a read-only RPC workload; write-heavy or compute-heavy workloads shift the bottleneck to `Env.flush` and `Expr` evaluation (`docs/ARCHITECTURE.md` §3).

## 5. Invariants and Boundaries

Mapped to `AGENTS.md` §3:

- **Invariant 18 (explicit HTTP and cron worker roles)**: the two roles are typed by `WorkerRole`; either can be disabled independently; `WorkerSupervisor` coordinates lifecycle; `/admin worker_roles` reports the active roles; `WorkerPool` members share one `JobQueue` with distinct `ownerId`s and global per-kind slot enforcement.
- **Invariant 19 (concurrent store and bounded HTTP throughput)**: `MemoryStore` uses per-model `ConcurrentHashMap` tables with copy-on-write rows and no global lock; HTTP admission remains bounded by connection/request permits, body cap, and optional dispatch timeout; `stats()` exposes concurrency capacity.

Known boundaries:

1. `MemoryStore` does not provide cross-row serializable transactions; `Env`'s undo log is per-`Env` instance (`Env.java:32-65`).
2. `JobQueue` atomicity remains single-JVM; cross-process claim still requires database `FOR NO KEY UPDATE SKIP LOCKED`.
3. `directDispatch=true` disables soft request cancellation; it is a deliberate throughput/latency-boundary trade-off.
4. `com.sun.net.httpserver.HttpServer` uses a single selector for HTTP parsing; scaling beyond this transport requires a different HTTP implementation (not part of the pure-JDK minimal server).
5. `WorkerPool` executes handlers in-process with no sandbox or OS process isolation; `instances` are JVM threads, not OS processes.

## 6. Verification and Code Index

| Surface | File | Tests |
| :--- | :--- | :--- |
| Lock-free store | `src/jodoo/core/MemoryStore.java` | `test/jodoo/core/http/ConcurrencyTest.java`, `test/jodoo/core/bdd/ConcurrencyScalingBddTest.java` |
| Bounded HTTP server, direct dispatch, role stats | `src/jodoo/core/http/ServerConfig.java`, `JodooServer.java` | `test/jodoo/core/http/ServerTest.java`, `ConcurrencyTest.java` |
| Multi-instance cron pool | `src/jodoo/core/worker/WorkerPool.java`, `WorkerControl.java`, `WorkerConfig.java`, `WorkerAdmin.java` | `test/jodoo/core/runtime/WorkerPoolTest.java` |
| HTTP/cron role supervisor | `src/jodoo/core/runtime/WorkerRole.java`, `WorkerSupervisor.java` | `test/jodoo/core/runtime/WorkerPoolTest.java`, `test/jodoo/core/bdd/WorkerRolesBddTest.java` |
| Behavior specifications | `features/worker_roles.feature`, `features/concurrency_scaling.feature` | `WorkerRolesBddTest.java` (10), `ConcurrencyScalingBddTest.java` (8) |

Full gate: `./run-tests.sh` → **462 PASS / 0 FAIL** (81 production classes, 22 `.feature` specifications, 51 registered test classes).
