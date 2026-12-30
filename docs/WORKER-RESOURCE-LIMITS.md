# Server Worker Resource Limits Specification

**Status**: Design specification (no implementation yet)
**Scope**: CPU time and memory protection for the durable server worker (`src/jodoo/core/worker/`, `src/jodoo/core/config/WorkerConfig.java`), covering in-process cooperative budgets and process-level hard limits.
**Related documents**: `features/server_worker.feature`, `features/worker_roles.feature`, `docs/ROADMAP.md` R46–R49 (agent sessions and objectives on the worker), `docs/AI-NATIVE-UI-UX.md` (bounded execution), `AGENTS.md` invariants 9, 22 and the no-crash / pure-JDK rules.

## 1. Problem and Goal

The worker currently limits **concurrency and leasing**, not **resource consumption**:

- `WorkerConfig` exposes `instances`, `maxWorkers`, `maxPerKind`, `pollIntervalMillis`, `leaseMillis`, `maxAttempts`, `backoffBaseMillis`, `drainTimeoutMillis`, `maxJobsPerPoll`, `cronEnabled`, `enabled`.
- `Worker.runJob` calls `JobHandler.run(env, job)` synchronously on a `ThreadPoolExecutor` thread. `JobQueue` tracks `state`, `attempts`, `max_attempts`, `lease_owner`, `lease_epoch`, `lease_until`, `singleton_key`, `result`, `error`.
- There is no per-job CPU budget, no heap budget, no memory admission control and no bound on stored `result` or `error` payloads.

A single runaway job (tight loop, unbounded query, large allocation, recursively triggered automation or objective) can occupy a worker slot until `leaseMillis` expires, or exhaust the JVM heap and take down every job and HTTP worker in the same process. Lease expiry alone does not stop CPU or memory consumption.

**Goal**: bound CPU time and memory per job and per worker pool, fail closed on breach, and keep recovery on the existing durable `ir.cron` / `ir.actions.server` / `job` state machine without introducing a second scheduler or queue.

## 2. Two Enforcement Tiers

CPU and memory have different enforceability inside one JVM. The specification therefore defines two tiers; they are complementary, not alternatives to be confused:

```text
Tier 1 (in-process, cooperative, pure JDK)
  Worker.tick()  --memory admission guard-->  claim job
  runJob()       --ThreadMXBean CPU budget + JobBudget checks + interrupt-->  JobHandler.run()
  result / error --payload caps-->  JobQueue.complete() / fail() / retry()

Tier 2 (process-level, hard, optional for untrusted or cron-driven pools)
  Supervisor JVM (-Xmx, OS CPU quota / RLIMIT_CPU, container memory.max)
    -> Worker process (same WorkerConfig and JobQueue contract)
    -> Hard kill on breach -> JobQueue.reap() recovers via lease expiry
```

**Honest limit**: Tier 1 cannot forcibly stop a tight loop that never checks a budget and cannot cap a single thread's heap allocation. Tier 2 is the only hard guarantee; Tier 1 provides fast detection, bounded damage and graceful degradation for the default in-process worker.

## 3. Configuration Contract

Extend `WorkerConfig` with immutable, validated fields and `Builder` accessors:

| Field | Type | Default | Meaning |
| :--- | :--- | :--- | :--- |
| `maxJobCpuMillis` | long | `0` (disabled) | Per-job CPU time budget; `0` preserves current behaviour |
| `cpuCheckIntervalMillis` | int | `100` | Cadence for budget checks inside long-running handlers |
| `jobMemoryAdmissionPercent` | int | `85` | Heap usage percent above which `tick()` stops claiming new jobs |
| `jobMemoryResumePercent` | int | `70` | Hysteresis threshold below which claiming resumes |
| `maxJobResultBytes` | int | `65536` | Maximum stored `result` bytes per job |
| `maxJobErrorBytes` | int | `8192` | Maximum stored `error` bytes per job |
| `maxJobPayloadBytes` | int | `262144` | Maximum accepted `payload` bytes per job |
| `cpuBreachPolicy` | enum `FAIL`, `RETRY` | `FAIL` | Whether a CPU breach dead-letters immediately or consumes an attempt |
| `workerHeapLimitBytes` | long | `0` (unmanaged) | Declared process heap limit for Tier 2; `0` means no declared limit |

**Validation**: `maxJobCpuMillis >= 0`, `cpuCheckIntervalMillis >= 1`, `1 <= jobMemoryResumePercent < jobMemoryAdmissionPercent <= 100`, all byte caps `>= 1`, `workerHeapLimitBytes >= 0`. Invalid values throw `IllegalArgumentException` at `Builder.build()` with no partial state; hostile parameter values never panic.

Defaults keep existing `features/server_worker.feature`, `worker_roles.feature` and the full Java suite green. Operators opt into strict budgets in production configuration.

## 4. Normative Requirements

### 4.1 CPU time

**JWR-CPU-001 — CPU budget measurement.** When `maxJobCpuMillis > 0`, `Worker.runJob` MUST measure the executing thread's CPU time via `java.lang.management.ThreadMXBean.getCurrentThreadCpuTime()` (with `isCurrentThreadCpuTimeSupported()` and `isThreadCpuTimeEnabled()` checked; where unsupported or disabled, the worker MUST fail closed before claiming a budgeted job or report the capability as unavailable in `worker_stats`). Elapsed wall-clock time MUST NOT be used as a substitute for CPU time; `leaseMillis` remains the separate wall-clock lease guard.

**JWR-CPU-002 — cooperative enforcement and cancellation.** The worker MUST expose a per-job `JobBudget` to `JobHandler.run` through `Env.context()` (for example `job_budget` carrying `remainingCpuMillis()`, `exhausted()` and `check()`), and MUST check the budget before handler invocation, after handler return and at `cpuCheckIntervalMillis` cadence while the job is active. On breach the worker MUST call `Thread.currentThread().interrupt()` and MUST mark the job with a `cpu_budget_exceeded` failure. Handlers that perform loops, batch reads or long RPC chains MUST call `budget.check()` at iteration boundaries. The specification MUST NOT claim that Tier 1 alone terminates a non-cooperative tight loop; that case requires Tier 2.

**JWR-CPU-003 — breach disposition.** A CPU breach MUST be recorded in `job.error` as a bounded plain reason containing `cpu_budget_exceeded`, measured CPU millis, configured budget, job kind and job id; it MUST NOT contain stack traces, SQL or secrets. With `cpuBreachPolicy = FAIL`, `Worker.runJob` MUST call `queue.fail(...)` (non-retryable `dead`) so a deterministic loop is not replayed. With `RETRY`, it MUST call `queue.retry(...)` and is bounded by `max_attempts` before `dead`. A breach MUST NOT be reported as `done`.

### 4.2 Memory

**JWR-MEM-001 — process heap ceiling (Tier 2).** A managed worker process MUST be launched with an explicit JVM `-Xmx` (or container `memory.max` with headroom for non-heap memory) when `workerHeapLimitBytes > 0`. The supervisor MUST refuse to start a managed pool whose declared heap limit exceeds the effective JVM maximum heap or cgroup limit, and MUST expose the configured ceiling in `worker_stats`. No job may raise or alter the process heap limit.

**JWR-MEM-002 — admission guard and hysteresis (Tier 1).** Before claiming new jobs, `Worker.tick()` MUST sample `MemoryMXBean.getHeapMemoryUsage()` and MUST NOT claim when used heap exceeds `jobMemoryAdmissionPercent`, emitting a `worker_memory_pressure` status. Claiming MUST resume only when usage falls below `jobMemoryResumePercent` so the guard does not oscillate. Already-leased jobs MUST be allowed to finish or fail normally; the guard MUST NOT kill active jobs by heap heuristic or leave them stuck without a lease. Under sustained pressure the worker MUST remain responsive to `worker_pause`, `worker_resume` and `restart` calls.

**JWR-MEM-003 — bounded job artifacts.** `JobQueue.enqueue`, `complete`, `retry` and `fail` MUST enforce `maxJobPayloadBytes`, `maxJobResultBytes` and `maxJobErrorBytes` before writing to the store. An oversized result or error MUST be replaced by a bounded `result_too_large` / `error_too_large` marker and MUST fail the job rather than silently truncating stored state or throwing an unhandled exception. `JobQueue` MUST NOT store unbounded handler output.

**JWR-MEM-004 — no second memory manager.** Memory protection MUST rely on the JVM heap, OS/container limits and the existing `Store` / `Env` transaction boundaries. It MUST NOT introduce a custom allocator, a second persistence layer, `sun.misc.Unsafe`, native code or a parallel job store.

### 4.3 Hard isolation (Tier 2)

**JWR-ISOL-001 — isolated worker process pool.** For untrusted, cron-driven or agent-driven job kinds, an operator MAY run a dedicated worker JVM or container with `-Xmx`, OS CPU quota (`RLIMIT_CPU` or `cpu.max`) and `memory.max`. The child process MUST use the same `WorkerConfig`, `JobQueue`, `JobHandler` registry and `ir.cron` / `job` records as the in-process worker; it MUST NOT introduce a second scheduler, queue or state machine.

**JWR-ISOL-002 — hard-kill recovery.** When the supervisor terminates a child process on CPU or memory breach, the job's lease remains in `running` until `lease_until` expires and `JobQueue.reap()` recovers it to `ready` (with backoff) or `dead` when `max_attempts` is exhausted. The supervisor MUST record the exit reason and MUST NOT mark the killed job `done`. `singleton_key` and idempotent handler contracts MUST prevent duplicate side effects on recovery. A hard-killed job that exceeded a hard limit MUST be reported with `worker_resource_limit_exceeded` rather than being silently retried forever.

## 5. Observability and Administration

**JWR-OBS-001 — stats and audit.** `worker_stats` MUST expose the configured CPU/memory limits, memory guard state (`normal`, `pressure`), sampled heap used/max, CPU budget breach count, memory-pressure admission count, hard-kill count where applicable, and active job count by kind. Values MUST be bounded numbers and plain strings; no secrets, stack traces or job payloads. The HTTP and worker control surfaces (`worker_stats`, `worker_pause`, `worker_resume`, `worker_tick`) MUST NOT gain new privileged operations beyond existing admin authorization.

**JWR-OBS-002 — Web Client presentation.** No new top-level menu or application. Resource-limit status appears in the existing worker administration view (if present) or `worker_stats` output using `docs/WEB-DESIGN-SYSTEM.md` semantic tokens and text labels (`Normal`, `Memory Pressure`, `CPU Limit Exceeded`), never color alone.

## 6. Compatibility and Invariants

- **Pure JDK, no crash (invariants)**: all new code uses `java.lang.management`, bounded arithmetic and `Result`/exception paths; no `unsafe`, no `panic`, no `unwrap`/`expect` in non-test code, no third-party dependency.
- **Transaction boundary (invariant 9)**: budget checks and admission guards do not open a second transaction; `JobQueue` state transitions follow the existing `Env` / `Store` commit rules.
- **No implicit elevation (invariant 22)**: resource limits never grant `sudo` or change `env.uid`; `JobBudget` is read-only context.
- **Backward compatibility**: defaults disable in-process CPU budgets and set generous caps so all existing worker, cron, agent objective and R46–R49 tests remain green; existing `JobHandler` implementations continue to compile and run unchanged.
- **No parallel infrastructure**: no second queue, scheduler, session store, ORM or process registry.

## 7. Verification and Phases

| Phase | Deliverables | Gate |
| :--- | :--- | :--- |
| **P1 — CPU budget and payload caps** | `WorkerConfig` CPU fields, `JobBudget` context, `ThreadMXBean` measurement, `FAIL` / `RETRY` disposition, `JobQueue` payload/result/error caps | `features/server_worker.feature` + Java BDD: budgeted handler completes, cooperative loop breaches with `cpu_budget_exceeded`, `FAIL` dead-letters without retry, `RETRY` bounded by `max_attempts`, oversized result/error/payload bounded, hostile config rejected; `./run-tests.sh` green |
| **P2 — Memory admission guard** | `MemoryMXBean` sampling, hysteresis, `worker_memory_pressure`, `worker_stats` fields | BDD with injectable memory sampler: pressure stops claiming, recovery resumes, active leases unaffected, pause/resume responsive; `./run-tests.sh` green |
| **P3 — Process-level hard isolation** | Optional managed worker JVM/container with `-Xmx`, OS CPU/memory limits, supervisor exit detection and lease recovery | BDD / integration harness with scripted child process: hard kill produces `worker_resource_limit_exceeded`, `reap()` recovers without duplicate side effects, stats report hard-kill count; `./run-tests.sh` green |

Each phase ships Gherkin scenarios first, TDD red→green→refactor tests in the existing worker test files, an English Conventional Commit, and `./run-tests.sh` PASS with no external network call.

## 8. Open Decisions to Confirm

1. **Default strictness**: keep `maxJobCpuMillis = 0` (opt-in, recommended for compatibility) versus a generous default such as 120000 ms for all jobs.
2. **Hard isolation scope**: enable Tier 2 only for explicitly tagged untrusted/agent job kinds, or for every managed worker pool.
3. **Admission guard action**: stop claiming new jobs only (recommended) versus also auto-pausing the worker and requiring manual resume.
4. **CPU breach policy default**: `FAIL` (recommended for deterministic loops) versus `RETRY` for transiently heavy cron jobs.
