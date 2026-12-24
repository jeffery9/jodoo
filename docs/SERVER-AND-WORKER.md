# Server and Worker

> This is an **internal technical document** describing the bounded HTTP server and durable background worker introduced on top of jodoo's dynamic `Registry` / `Env` / `Store` core. All claims are grounded in `src/jodoo/core/http/` and `src/jodoo/core/worker/`; project invariants and verification entry points are authoritative in `AGENTS.md`. Paths and line numbers below are relative to the repository root `jodoo/`.

## 1. Scope and Positioning

Odoo's process model separates a WSGI HTTP server (`ThreadedWSGIServer`, `GeventWSGIServer`, `PreforkServer`) from cron/worker processes, while ERPForAll's Rust server uses event-loop permits, a `spawn_blocking` pool, a durable job runner with lease/reaper/slots, and isolated document workers. jodoo is an embedded, pure-JDK 17 prototype with **zero third-party dependencies** and **no `main` entry point in production `src/`**; the host starts and stops a `JodooServer` and an optional attached `Worker`.

| Concern | Odoo | jodoo |
| :--- | :--- | :--- |
| HTTP transport | WSGI server with thread / gevent / prefork models | `com.sun.net.httpserver.HttpServer` with two bounded executor pools and semaphore gates |
| Admission control | OS accept queue, worker memory/time limits | `connections` and `requests` semaphores, body limit, dispatch timeout, readiness probe |
| Background execution | `ir.cron` + worker processes | `jodoo.job` durable queue + `Worker` poll loop + `ir.cron` scheduler |
| Claim / retry primitive | `FOR NO KEY UPDATE SKIP LOCKED` on `ir_cron` | Per-queue `synchronized` state machine + `lease_epoch` fence over `Env` |
| Isolation unit | OS process | Single JVM generation-pinned `Env`; no process fork or sandbox |

## 2. HTTP Server Layer (`jodoo.core.http`)

### 2.1 Transport-independent dispatch

`RpcServer` exposes three payload handlers returning the immutable `RpcServer.Reply(int status, String json)` record (`src/jodoo/core/RpcServer.java:30,91-98,218`): `handleHealth()`, `handleJsonRpc(String)`, and `handleAdmin(String)`. Its legacy `start(port)` binds the same three handlers to `HttpServer` (`RpcServer.java:80-89`), so `JodooServer` reuses the exact dispatch chain (`MetaAdmin → IrAdmin → ModuleMetaAdmin → ResAdmin → CRUD/invoke` for `/jsonrpc`, `ModuleAdmin → ModuleMetaAdmin → MetaAdmin → IrAdmin → ResAdmin → core admin` for `/admin`) with no duplicated business logic.

### 2.2 Configuration

`ServerConfig` is immutable with a validated builder (`src/jodoo/core/http/ServerConfig.java:4-80`):

| Parameter | Default | Purpose |
| :--- | :--- | :--- |
| `host` / `port` | `127.0.0.1` / `0` | Bind address; `0` selects an ephemeral port |
| `maxConnections` | 256 | Connections permit (`Semaphore`, fair) |
| `maxRequests` | 32 | Concurrent in-flight request permit (`Semaphore`, fair) and dispatch pool size |
| `permitWaitMillis` | 5,000 | Maximum wait for a request permit |
| `requestTimeoutMillis` | 120,000 | Maximum wait for dispatch execution |
| `drainTimeoutMillis` | 10,000 | Maximum wait for in-flight requests during `stop()` |
| `maxBodyBytes` | 4 MiB | Content-Length pre-check plus streaming read cap |
| `workers` | `clamp(4, 32, 2 × CPUs)` | Accept-pool thread count |
| `directDispatch` | `false` | Inline dispatch on accept workers for higher RPS (disables soft timeout) |
| `httpEnabled` | `true` | Enables the `http` worker role |

### 2.3 Admission pipeline

`JodooServer` (`src/jodoo/core/http/JodooServer.java:41-375`) implements the `http` worker role and has a state machine `NEW → RUNNING → DRAINING → STOPPED` and two dedicated thread pools: `acceptPool` (`workers` threads) owns exchange I/O and waits; `dispatchPool` (`maxRequests` threads) executes `RpcServer.Reply` callables. Separation prevents deadlock: waiting threads never occupy dispatch threads.

1. **Connection gate**: `accept()` rejects with `503` when state is not `RUNNING` or `connections.tryAcquire()` fails (`JodooServer.java:163-179`). A bounded accept queue rejects with `503` on `RejectedExecutionException`.
2. **Request gate**: `serve()` sets `X-Request-Id: req-<monotonic>`, then enforces `draining` and `requests.tryAcquire(permitWaitMillis)`; failure returns `503` (`JodooServer.java:181-210`).
3. **Body gate**: `readBody()` rejects Content-Length or streamed bodies above `maxBodyBytes` with `413`, and decodes UTF-8 only after full accumulation to avoid split multi-byte characters (`JodooServer.java:296-324`).
4. **Dispatch gate**: `dispatchPool.submit(...)` + `Future.get(requestTimeoutMillis)` returns `504` on `TimeoutException` and cancels the future; `ExecutionException` returns `400` (`JodooServer.java:224-253`). An `AtomicBoolean responded` guard guarantees a single response writer even if a cancelled dispatch finishes later (`JodooServer.java:314-329`).
5. **Probes**: `/health` returns generation, model count, state, active requests, and optional worker stats; `/health/live` returns `200` until `STOPPED`; `/health/ready` returns `200` only when `RUNNING` and `503` while draining (`JodooServer.java:263-281`).

### 2.4 Graceful drain

`stop()` transitions `RUNNING → DRAINING`, shuts down `acceptPool` (queued tasks run, no new tasks accepted), keeps the listener bound so new requests receive `503`, waits on `drainLock` until `activeRequests == 0` or `drainTimeoutMillis` elapses, then closes the listener, cancels both pools, stops the attached `Worker`, and sets `STOPPED` (`JodooServer.java:124-146`). `stats()` exposes counters `completed`, `failed`, `rejected`, `timedOut`, `activeRequests`, and permit availability (`JodooServer.java:148-166`).

## 3. Worker Subsystem (`jodoo.core.worker`)

### 3.1 Declarative models

`WorkerDefs` declares `ir.cron` and `jodoo.job` as `ModelDef` contributions (`src/jodoo/core/worker/WorkerDefs.java:15-82`), opt-in via `RegistryPresets.withWorkerModels(base)` (`src/jodoo/core/http/RegistryPresets.java:37-41`). All reads and writes pass through `Env`, so worker rows obey field validation and generation pinning.

- `ir.cron`: `name`, `model`, `method`, `args` (JSON array string), `interval_type` (`minutes`/`hours`/`days`/`weeks`/`months`), `interval_number`, `numbercall` (`-1` = unlimited), `doall`, `nextcall`, `lastcall`, `active`, `state`, `uid`, `failed`. Only `state=function` is executed; `code` is stored but never evaluated as Python.
- `jodoo.job`: `name`, `kind`, `state` (`ready`/`running`/`done`/`dead`), `payload`, `result`, `error`, `sequence`, `attempts`, `max_attempts`, `run_after`, `lease_owner`, `lease_epoch`, `lease_until`, `singleton_key`, `cron_id` (`ondelete=set_null`), `created_at`, `finished_at`.

### 3.2 Durable job state machine

`JobQueue` (`src/jodoo/core/worker/JobQueue.java:21-308`) serializes all transitions on the queue instance and creates a fresh `Env` per operation:

| Transition | Method | Guard and effect |
| :--- | :--- | :--- |
| Enqueue | `enqueue` (`:52-76`) | Active `singleton_key` deduplication returns the existing id; otherwise creates `state=ready`, `run_after=now` |
| Claim | `claim` (`:82-111`) | Selects `ready` with `run_after <= now`, ordered by `sequence, id`; respects global/per-kind capacity and active singletons; sets `state=running`, `lease_epoch+1`, `lease_until=now+leaseMillis`, `attempts+1` |
| Complete | `complete` (`:113-128`) | Requires `state=running`, matching `lease_epoch` and `lease_owner`; writes `done`, `result`, clears lease |
| Retry | `retry` (`:130-146`) | Requires lease match; `attempts >= max_attempts` → `dead`; otherwise `ready` with exponential backoff `backoffBaseMillis << (attempts-1)` |
| Dead-letter | `fail` (`:148-153`) | Requires lease match; immediate `dead` for non-retryable failures |
| Reap | `reap` (`:168-191`) | `running` with `lease_until <= now` returns to `ready` with backoff or `dead` when attempts are exhausted |

`lease_epoch` is the fencing token: any completion, retry, or failure carrying a stale epoch or a different owner is rejected without modifying the row (`JobQueue.java:291-294`). `Stats` tracks per-state counts plus `claimed`, `completed`, `retried`, `reaped`, and `deadLettered` (`JobQueue.java:26-27,208-220`).

### 3.3 Runner, cron and slots

`Worker` (`src/jodoo/core/worker/Worker.java:30-257`) owns a `JobQueue`, a `ConcurrentHashMap<String, JobHandler>` registry, a single-thread `ScheduledThreadPoolExecutor` polling at `pollIntervalMillis`, and a bounded `ExecutorService` of `maxWorkers` threads. `WorkerConfig` is immutable with validated builder (`src/jodoo/core/worker/WorkerConfig.java:6-107`), adding `instances` (multi-member pool size) and `enabled` (cron role flag); an injectable `LongSupplier clock` makes lease expiry, backoff, and cron deterministic in tests (`Worker.java:56-73`).

Each `tick()` (`Worker.java:149-191`) performs: reap expired leases → enqueue due `ir.cron` rows and atomically advance `nextcall` / `numbercall` via `Env.inTransaction` → claim up to `maxJobsPerPoll` within `maxWorkers - activeWorkers` and `maxPerKind` → dispatch. `runJob()` (`Worker.java:193-215`) invokes the registered handler on a fresh `Env`, then calls `complete` on success or `retry` on `Exception`; uncaught `Error` leaves the lease to expire and be reaped. The built-in `"ir.cron"` handler resolves `model`/`method`/`args` from the payload and calls `env.invoke(model, List.of(), method, invokeArgs)` (`Worker.java:217-233`).

Lifecycle: `start()` schedules `tickIfRunning`; `startPaused()` enters `PAUSED` without scheduling (manual polling); `pause()` / `resume()` switch `RUNNING ↔ PAUSED`; `stop()` drains in-flight jobs up to `drainTimeoutMillis` and sets `STOPPED` (`Worker.java:94-142`). `stats()` exposes state, paused flag, active workers, registered kinds, `lastError`, and queue statistics (`Worker.java:246-257`).

### 3.4 Admin surface and coordinated startup

`WorkerAdmin` (`src/jodoo/core/worker/WorkerAdmin.java:10-79`) serves `/admin` actions `worker_stats`, `worker_enqueue`, `worker_job`, `worker_pause`, `worker_resume`, `worker_tick`, and `worker_roles`, and accepts any `WorkerControl` (single `Worker` or `WorkerPool`). `JodooServer(rpc, config, worker)` constructs `WorkerAdmin` and checks `supports(action)` before falling back to `RpcServer.handleAdmin`; `/admin worker_roles` additionally reports both the `http` and `cron` roles (`JodooServer.java:291-320`). `start()` starts the attached worker and `stop()` drains it after HTTP requests (`JodooServer.java:95-146`). For full two-role supervision, see `WorkerSupervisor` in [CONCURRENCY-AND-SCALING.md](./CONCURRENCY-AND-SCALING.md).

## 4. Invariants and Boundaries

Mapped to `AGENTS.md` §3:

- **Invariant 16 (server admission and drain)**: `/jsonrpc`, `/admin`, and `/health` share one transport-independent dispatch; connection/request permits, body cap, and dispatch timeout bound resources; `/health/ready` and `503` report draining; `stop()` waits for in-flight requests before stopping the attached worker.
- **Invariant 17 (durable job state machine)**: `jodoo.job` transitions are serialized within one JVM through `Env`; claim increments `lease_epoch`; `complete`/`retry`/`fail` require `(state=running, lease_epoch, lease_owner)`; `reap` recovers expired leases; retries use exponential backoff and dead-letter at `max_attempts`; `ir.cron` enqueue and `nextcall` advancement are atomic.

The host-side startup entry script `./run-server.sh` (`host/JodooServerMain.java`) demonstrates the coordinated lifecycle without placing a `main` in production `src/`: it composes `RegistryPresets.withResModels(WorkerDefs.defs())` (meta-model, IR, `res.*`, and worker models), builds `RpcServer`/`ModuleManager` with all opt-in admin bridges enabled, loads `JodooConfig`, optionally installs `RegistrySync` for multi-node generation sync, and starts both roles via `WorkerSupervisor`. A shutdown hook calls `supervisor.stop()` on `SIGINT`/`SIGTERM` so HTTP requests drain before cron jobs stop. When sync is enabled, `/admin registry_sync_status` and `/admin registry_sync_now` report and trigger generation catch-up; see [REGISTRY-SYNC.md](./REGISTRY-SYNC.md).

Known boundaries (current design, not hidden defects):

1. **Single-JVM atomicity**: `JobQueue` uses instance-level `synchronized`; cross-process claim requires database-level `FOR NO KEY UPDATE SKIP LOCKED` and is not implemented.
2. **Soft dispatch timeout**: `Future.cancel(true)` interrupts cooperative handlers, but Java cannot forcibly kill a blocked thread; a timed-out handler may still complete its `Store` writes. `responded` only prevents double responses.
3. **No external process isolation**: `Worker` executes `JobHandler` in-process; there is no cgroup, seccomp, memory cap, or per-document subprocess worker.
4. **Job handlers are Java functions**: unlike `Expr` compute rules, a `JobHandler` cannot be serialized into `ir.model` or declared through `/admin`. `ir.cron` invokes model method layers that are already registered in-process.
5. **No HTTP authentication, TLS, or WebSocket**: `JodooServer` binds loopback by default and exposes unauthenticated `/jsonrpc` and `/admin`, consistent with the prototype's existing `RpcServer` scope.

## 5. Verification and Code Index

| Surface | File | Tests |
| :--- | :--- | :--- |
| Bounded HTTP server | `src/jodoo/core/http/ServerConfig.java`, `JodooServer.java` | `test/jodoo/core/http/ServerTest.java` (8 cases) |
| Dispatch refactor | `src/jodoo/core/RpcServer.java` | `test/jodoo/core/test/RpcServerTest.java` (13 cases) |
| Job queue, worker, cron | `src/jodoo/core/worker/*.java`, `RegistryManager.java` | `test/jodoo/core/worker/WorkerTest.java` (11 cases) |
| Behavioral specification | `features/server_worker.feature` | `test/jodoo/core/bdd/ServerWorkerBddTest.java` (16 scenarios) |

Full gate: `./run-tests.sh` → **462 PASS / 0 FAIL** (51 registered test classes, 22 `.feature` specifications).
