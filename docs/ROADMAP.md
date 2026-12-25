# jodoo Evolution Recommendations and Priority Route

> This is an **internal recommendations document** for jodoo, based on the current implementation in `src/jodoo/core/` and `addons/`, the 28 core invariants in `AGENTS.md` §3 and known semantic boundaries in §5, the microbenchmarks in `docs/ARCHITECTURE.md` §3, and the live-server Odoo 19 comparison in `docs/BENCHMARK.md`. It proposes prioritized improvements with acceptance criteria.
>
> **Positioning statement**: everything marked **Open** or **Partially addressed** below is a **recommendation, not an implemented or verified capability**; items marked **Closed** record work already completed with its evidence. Each recommendation states its evidence source, expected benefit, constraints, and acceptance method. Once implemented, update the corresponding `features/*.feature` and Java test cases first, then register the corresponding mechanism document in `docs/README.md` §2. This document does not record HEAD commit hashes; source state is described only as "consistent with the current implementation" plus file paths/line numbers.
>
> **Path convention**: all source, specification, and script paths are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`).

## 0. Evaluation Baseline

Current baseline: **657 Java PASS / 96 JS PASS / 0 FAIL**, 107 Java production sources, 26 `.feature` specifications, 71 test Java sources, 14 mechanism documents (`docs/README.md` §3 is empty). Implemented mechanisms cover declaration composition, inheritance and method-layer chains, ORM, computed-field dependencies and backend value propagation, meta-model, xmlid, module lifecycle, IR (`ir.ui.view`, `ir.ui.menu`, `ir.actions*`, `ir.attachment`), Odoo base `res.*`, three-layer access control (`ir.model.access`, field groups, `ir.rule`), bounded HTTP server, durable multi-instance cron worker pool, explicit HTTP/cron worker roles, lock-free `MemoryStore` with immutable copy-on-write rows and `(model, field)` equality indexes, JDBC `Store` and `ConnectionPool` with generation-scoped bootstrap settlement, batched reads and parameterised JSONB candidate lookups, precomputed write-time tables in `Registry`, properties-based startup configuration, the `./run-server.sh` host entry point, cross-VM registry generation synchronization over a shared `Store` with optional PostgreSQL `LISTEN/NOTIFY` wakeup, the Odoo-style `web` addon and webclient with SDK/Runtime/App layering and OWCS identity surfaces, external compiled Java addon packages, AGPL-3.0 licensing, and security/SQL-injection hardening.

`scripts/bench_vs_odoo.py` + `docs/BENCHMARK.md` provide a repeatable live-server comparison against Odoo 19 on an aligned dynamic model. The authoritative comparison uses **`jodoo-postgresql` + PostgreSQL 16 vs Odoo 19 + PostgreSQL 16** (two independent PostgreSQL 16 containers, `jodoo-bench-pg` and `jodoo-bench-odoo-db`; `jodoo-jdbc` is a target alias); `jodoo-mem` is only a non-authoritative in-memory reference. With jodoo's `synchronous_commit=off` and Odoo at default `on`, the five-trial median of independent 10-round aggregates (`out-test/bench-baseline-2.json` … `bench-baseline-6.json`) reaches **8 of 8 operations at ≥10x** (11.90x–32.79x, geometric mean 15.70x; clean single trial `bench-baseline-6.json` 16.20x, `unlink_batch_10` 17.12x). With equal durable `synchronous_commit=on` on both instances, committed single-row insert and delete are capped by ~1.0–1.2 ms shared WAL fsync (2.28–3.67x), while reads, queries and batch write reach 9–30x. The earlier 21.14x / 8-of-8 result was measured with `jodoo-mem` and is not used as the authoritative 10x claim. R13 accelerated `JdbcStore` 45–342x; the coherent row cache, batch `putAllIfRevision`, native per-model sequences and batched delete brought the fair DB comparison from 0.8–2.3x to 6.8–30.4x; R2 reduced memory-store batch unlink from 0.564 ms to 0.245 ms; R1 removed full-row defensive copies on reads. Remaining low-risk and architectural optimization opportunities are recorded in `docs/BENCHMARK.md` §3.3.

Recommendations are prioritized along three dimensions rather than by feature count:

1. **Invariant compatibility**: must not violate the 28 core invariants in `AGENTS.md` §3 (especially invariant 1, no model class generation; invariant 5, zero third-party dependencies; invariant 11, meta-model isomorphism with "Java method layers are not serialized into the meta-model"; invariant 6, business modules externalized; invariant 22, three-layer access control; invariant 9, `Store` implementations do not define transaction boundaries outside `Env`).
2. **Evidence strength**: prioritize deterministic issues backed by measurements (`docs/ARCHITECTURE.md` §3.2, `docs/BENCHMARK.md` §3) or explicitly recorded in `AGENTS.md` §5; avoid unsupported performance or security claims.
3. **Benefit / risk ratio**: eliminate architecture-independent naive implementation bottlenecks first, then close semantic loops, then tidy engineering structure.

### AI-era positioning and architectural pillars

**Goal**: make jodoo the application infrastructure for the AI era — a deterministic,
embeddable, Odoo-compatible business substrate where AI agents are first-class callers
rather than screen scrapers. Every business capability is exposed as a typed,
identity-scoped, transactional, auditable tool over the same `Registry` and `Env`
that the human webclient uses. This is a **positioning statement for the R1–R31
recommendations**, not a claim that the vision is implemented.

**Why the current architecture fits**: pure JDK 17 with zero third-party runtime
dependencies (invariant 5); a generation-immutable `Registry` and declarative
`ir.model*` meta-model that make the application schema machine-readable at runtime;
`Expr` DSL, compiled `Domain`, and rank-ordered compute settlement that give
deterministic semantics without a Python interpreter or `safe_eval` (invariants 1/5);
`Env` undo log, `Store.Tx`, and `rev`-guarded optimistic writes that make tool calls
atomic and rollback-safe (invariant 9); three-layer `AclService` with `CallContext`
that scopes every call to an authenticated identity (invariant 22); a WASM kernel
for browser-side domain evaluation; and an 8/8 ≥10x fair-DB benchmark giving
agents a high iteration budget per unit of latency.

| Pillar | What AI-era infrastructure requires | Roadmap items |
| :--- | :--- | :--- |
| Agent-native contract surface | Typed tools derived from `Registry`, semantic RPCs (`onchange`, `default_get`, `name_get`, `read_group`), exact decimal precision, hierarchy domains | R14, R21, R24, R25 |
| Identity, tenancy and isolation | Session authentication, per-database and per-company isolation, `dbfilter`, active-record visibility, ACL-bound tools with no implicit `sudo()` | R18, R19, R20, R22, R23 |
| Transactional determinism and audit | Cursor bound to `Env`, savepoint/rollback test harness, persisted agent transcript, gap-safe formal numbering, model output treated as untrusted data only | R10, R15, R16, R21, R27 |
| Realtime and event fabric | `bus.bus` with WebSocket + long-polling fallback, cross-process `LISTEN/NOTIFY` fan-out, chatter and automation events for agent-human handoff | R26, R29, R30 |
| Shared human/agent UX | Odoo Select → Act semantics used by both human and agent, transient wizard models, server-side `onchange`, realtime form updates | R17, R24, R30, R31 |
| Verifiable operations | Gherkin/TDD-only promotion, deterministic `FakeJdbc` and test cursor, CI + CLA enforcement, repeatable benchmark, i18n | R11, R12, R16, R28, `.github/workflows/ci.yml` |

**Sequencing**: Stage A/B establish the low-latency DB foundation, exact numeric
semantics, identity/session, and the realtime bus; Stage C adds multi-tenant
isolation, the built-in agent runtime, and business-event models; Stage D keeps the
verification and benchmark discipline current. Non-goals remain §8: no Python
interpreter, no generated model classes, no third-party runtime dependencies, no
implicit permission elevation, and no uncontrolled agent code execution or network
egress.

**Success criterion**: an external AI agent can authenticate, discover its typed
tool surface from `Registry`, execute a multi-step business transaction under
`AclService` and `Env` rollback, receive realtime bus notifications, and replay a
persisted transcript — on pure JDK with zero third-party runtime dependencies,
full `./run-tests.sh` PASS, and the tuned 8/8 ≥10x benchmark preserved.

---

## 1. Recommendations at a Glance

| ID | Recommendation | Category | Priority | Status | Primary Evidence | Disruptiveness |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Performance** | | | | | | |
| R13 | Eliminate per-RPC `Env.bootstrap` full-store default/compute scans on `JdbcStore` | Performance | P0 | Closed | `BENCHMARK.md` §3 (45–342x JDBC speedup); `BootstrapLedger.java`, `Env.java`, `Store.java`, `JdbcStore.java` | Low–Medium |
| R1 | Make `Store` rows immutable / copy-on-write and remove full-row copies on reads | Performance | P0 | Closed | `Store.java` `getField`/`immutableRows`, `MemoryStore.java`, `Env.java` COW writes, `StoreCrudTest.immutableRowsAndGetField` / `undoWithImmutableRows`, `BENCHMARK.md` §3 | Low |
| R2 | Precompute required-field sets, proxy edges, and incoming-reference tables into `Registry` | Performance | P0 | Closed | `Registry.java` `buildWriteTimeTables`; `EvolutionTest.precomputedWriteTimeTablesTrackGenerations`; `BENCHMARK.md` | Low |
| R3 | Add lightweight `(model, field)` indexes to replace full-table `search` scans | Performance | P1 | Closed | `Store.java` `indexField`/`indexLookup`/`indexKey`, `MemoryStore.java`, `Domain.java` `candidates`, `Env.java` `candidateIds`, `ExprDomainTest.indexedDomainCandidates`, `BENCHMARK.md` §3 | Medium |
| R4 | Push domain / `rank` / `order` down to SQL in `JdbcStore` | Performance | P1 | Partially addressed | `JdbcStore.java` `indexLookup`/`indexLookupAny`, `Store.java` `indexLookupAny`, `Env.java` `candidateRows`/`unlinkCascade`, `ConnectionPoolTest.jdbcFieldIndexPushdown`/`jdbcBatchedCascadeLookup`, `BENCHMARK.md` §3 | Medium |
| R5 | Merge incremental declarations for the same model in `dynamicDefs`, or implement incremental `compose` | Performance | P2 | Partially addressed | `RegistryManager.mergeExtension`/`isCurrent`/`requireCurrent`, `BootstrapLedger` weak generation keys, `EvolutionTest.mergedDynamicDeclarations`/`oldGenerationLifecycleBoundary` | Medium |
| **Database layer and Odoo runtime compatibility** | | | | | | |
| R14 | Odoo `decimal.precision` (`dp`) and rounded numeric / monetary fields | DB compatibility | P1 | Closed | `src/jodoo/core/meta/FieldType.java`, `FieldDef.java`, `src/jodoo/core/expr/Values.java`, `src/jodoo/core/orm/PrecisionService.java`, `src/jodoo/core/res/DecimalPrecisionDefs.java`, `src/jodoo/core/http/RegistryPresets.java`, `RpcServer.java`; `features/orm.feature`, `features/rpc.feature`, `test/jodoo/core/bdd/DecimalPrecisionBddTest.java`, `RpcBddTest.java` | High |
| R15 | Odoo-style DB cursor (`sql_db.Cursor`) over `ConnectionPool` | DB layer | P1 | Closed | `src/jodoo/core/store/Cursor.java`, `Store.java`, `JdbcStore.java`, `src/jodoo/core/meta/CallContext.java`, `src/jodoo/core/orm/Env.java`, `test/jodoo/core/runtime/FakeJdbc.java`, `DbCursorTest.java`, `features/sql_injection.feature`, `features/orm.feature` | Medium |
| R16 | Test-only connection pool and test cursor (`TestCursor` savepoint/rollback semantics) | DB layer | P1 | Closed | `test/jodoo/core/runtime/TestPool.java`, `TestCursor.java`, `TestCursorTest.java`, `FakeJdbc.java`, `src/jodoo/core/store/Cursor.java`, `JdbcStore.java`, `features/orm.feature` | Low–Medium |
| R19 | Multiple databases with per-DB `RegistryManager` / `Store` and `db_name` / `db_list` | DB layer | P2 | Closed | `DatabaseCatalog.java`, `DatabaseManager.java`, `ServerConfig.java`, `host/JodooServerMain.java` | High |
| R20 | `dbfilter` database selection and HTTP database routing | DB layer | P2 | Closed | `DatabaseManager.java`, `JodooServer.java`, `JodooConfig.java`, `AGENTS.md` §5 | High |
| **Semantics** | | | | | | |
| R6 | Complete cross-model dot-path dependency triggering | Semantics | P1 | Closed | `Registry.java` `addCrossTriggers`/`addRankEdges`; `features/orm.feature`; `ComputeDependencyTest.java` | Low |
| R17 | Transient models (`TransientModel`, `_transient`, expiration and vacuum) | Semantics | P1 | Closed | `src/jodoo/core/meta/ModelDef.java`, `Model.java`, `Registry.java`, `MetaModelCodec.java`, `ModelIntrospector.java`, `src/jodoo/core/orm/Env.java`, `src/jodoo/core/ir/AclService.java`, `features/orm.feature`, `test/jodoo/core/bdd/TransientModelBddTest.java` | Medium |
| R7 | Synchronize inverse sides of `MANY2MANY` relations | Semantics | P2 | Closed | `Env.java` `syncMany2ManyInverse`, `features/orm.feature`, `OrmBddTest.ormSymmetricMany2ManyInverse` | Medium |
| R8 | Apply `ondelete` cascading cleanup of user data on module uninstall | Semantics | P2 | Closed | `ModuleManager.java` `uninstall`, `features/modules.feature`, `ModulesBddTest.uninstallPropagatesOndeleteToExternalReferences` | Medium |
| R9 | Define the insertion point and boundaries for ACL / record rules | Semantics | P2 | Closed | `AGENTS.md` §3 invariant 22; `features/access_control.feature`; `AclService.java`, `AccessControlBddTest.java`, `AclServiceTest.java` | High |
| R10 | Define cooperative semantics between `Env` and JDBC transactions | Semantics | P2 | Partially addressed | `Store.Tx`/`openTransaction`, `Env.begin`/`commit`/`rollback`, `JdbcStore.JdbcTx` + atomic `INSERT ... ON CONFLICT ... RETURNING` sequence, record/sequence upserts and `rev`-guarded optimistic writes, `ConnectionPool`/`PooledConnection`, `features/orm.feature`, `ConnectionPoolTest.jdbcTransactionIsolationWithEnv`, `OrmBddTest.ormJdbcTransactionBoundary`/`ormCrossProcessJdbcSequence`/`ormJdbcRevisionConflict` | High |
| R18 | Multi-company defaults, `allowed_company_ids`, and company-aware ACL / record rules | Semantics | P2 | Closed | `Env.java` `withContext`/`withDefaultContext`/`defaultGet`/`create`/`write`, `CompanyService.java`, `AclService.java` `Context`/`parseDomain`, `features/access_control.feature`, `MultiCompanyBddTest.java` | Low–Medium |
| **Engineering** | | | | | | |
| R11 | Complete the target package migration in `AGENTS.md` §6.1 and remove transitional bidirectional coupling | Engineering | P2 | Closed | `AGENTS.md` §6.1; empty `src/jodoo/core/` root; dependency-free `store`/`config` leaves; `meta.Call`/`meta.CallContext`/`meta.ServerActionHandler`/`meta.BootstrapLedger` SPIs; `http.RegistryPresets`; 0 inter-package cycles verified by import audit | Medium |
| R12 | Add repeatable in-repo performance regression cases (mechanism document set complete) | Engineering | P3 | Closed | `PerformanceRegressionTest.java`, `TestSuite.java`, `BENCHMARK.md`, `scripts/bench_vs_odoo.py`; `docs/README.md` §3 empty | Low |
| **Odoo platform and semantics expansion** | | | | | | |
| R22 | HTTP authentication, sessions, password hashing and TLS | Platform | P1 | Closed | `src/jodoo/core/http/PasswordHasher.java`, `SessionStore.java`, `RpcServer.java`, `JodooServer.java`, `ServerConfig.java`, `JodooConfig.java`, `features/access_control.feature`, `HttpAuthenticationBddTest.java`, `docs/BENCHMARK.md` | High |
| R23 | `active` archiving and `active_test` context | Semantics | P1 | Closed | `Query.java` `effectiveDomain`, `Env.java` `withContext`/`scoped`/`withDefaultContext`, `CallContext.java`, `RpcServer.java`, `features/orm.feature`, `features/rpc.feature`, `OrmTest.java`, `RpcBddTest.java` | Low–Medium |
| R24 | Server-side `onchange`, `default_get` and naming RPCs | Semantics | P1 | Closed | `Env.java` `defaultGet`/`nameGet`/`nameSearch`/`nameCreate`, `RpcServer.java` `dispatch` (`default_get`/`name_create`/`onchange`), `OnchangeService.java`, `features/orm.feature`, `features/rpc.feature`, `OrmTest.java`, `RpcBddTest.java` | Medium |
| R25 | `read_group` and `child_of` / `parent_of` hierarchical domains | Semantics/Perf | P1 | Closed | `Env.java` `readGroup`/`parent_path` maintenance, `ReadGroup.java`, `Domain.java` `child_of`/`parent_of` + `parent_path` fast path, `Reader.java` `ids`, `features/orm.feature`, `ExprDomainTest.java`, `PerformanceRegressionTest.java` | Medium |
| R26 | `mail.thread`, chatter, followers and activities | Business | P1 | Closed | `addons/mail/` (`manifest.toml`, `data/mail_models.xml`, `security/ir.model.access.csv`, `models/MailDefs.java`, `MailService.java`, `MailModels.java`), `AddonCode.ModelSpec` mixin flag, `ModuleManager.java`, `Domain.java` implicit AND, `features/orm.feature`, `MailThreadBddTest.java`, `ExprDomainTest.implicitAnd` | High |
| R30 | HTTP realtime / WebSocket bus with long-polling fallback | Platform | P1 | Closed | `src/jodoo/core/bus/` (`BusDefs.java`, `BusService.java`, `BusSignal.java`, `WebSocketServer.java`), `JdbcStore.java` `busSignal`, `RpcServer.java` `/longpolling/poll`, `JodooServer.java`, `ServerConfig.java`, `JodooConfig.java`, `addons/web/static/sdk/bus.js`, `addons/web/static/app.js`, `features/realtime_bus.feature`, `RealtimeBusBddTest.java`, `test/js/realtime-bus.test.js` | High |
| R27 | `ir.sequence` formal numbering (prefix/suffix/padding/date range) | Business | P2 | Closed | `src/jodoo/core/ir/SequenceDefs.java`, `SequenceService.java`, `Store.java` `nextSequence`, `JdbcStore.java`, `MemoryStore.java`, `RpcServer.java`, `ResDefs.java`, `features/orm.feature`, `IrSequenceBddTest.java` | Medium |
| R28 | Internationalization (`res.lang`, inline field translations and catalogs) | Platform | P2 | Closed | `ResDefs.java`, `FieldDef.java`, `I18nService.java`, `Env.java`, `ModelIntrospector.java`, `RpcServer.java`, `AGENTS.md` §5 | High |
| R29 | CSV import/export and `base.automation` | Business | P2 | Closed | `CsvService.java`, `AutomationDefs.java`, `AutomationService.java`, `Env.java`, `RegistryPresets.java`, `RpcServer.java`, `AGENTS.md` §5 | High |
| R31 | Attachment filestore, IR metadata, currency rate, webclient pipeline and runtime ops | Completeness | P2 | Open | `AttachmentService.java`, `IrDefs.java`, `JodooConfig.java`, `AGENTS.md` §5 | Medium–High |
| R32 | Flex Field: Oracle-style flexfields and revision-safe Odoo `property.definition` / JSON `properties` | Platform | P2 | Closed | `src/jodoo/core/orm/FlexDefs.java`, `FlexService.java`, `Env.java`, `src/jodoo/core/meta/FieldDef.java`, `ModelDef.java`, `Model.java`, `Registry.java`, `src/jodoo/core/http/RegistryPresets.java`, `features/flex_field.feature`, `FlexFieldBddTest.java` | High |
| **AI agent runtime** | | | | | | |
| R21 | Built-in LLM-agnostic agent runtime with typed tool registry and bounded loop | AI | P2 | Open | `Env.java`, `meta.Call`, `AclService.java`, `ServerActionService.java`, `JodooConfig.java`, `ServerConfig.java`; `AGENTS.md` §3/§5 | High |

---

## 2. Performance Recommendations (P0–P2)

The architecture itself is not the bottleneck: a 1-layer method call takes **44 ns**, a 21-layer super chain **260 ns**, and full `compose` on generation change **425 µs**; meanwhile `env.read` takes **232 ns/call**, entirely from `MemoryStore.get`'s full-row copy, and `env.create` **159 µs/row** and `env.search` **18.6 µs/row** (synthetic model with 211 fields / 5,000 rows, JDK 17.0.4.1, single thread, one-off microbenchmark; see `docs/ARCHITECTURE.md` §3.2). The live-server comparison (`docs/BENCHMARK.md`) adds the production-path finding that `Env.bootstrap` dominates `JdbcStore` latency. All recommendations below therefore **leave the "metadata + ordered function-layer chains + generation-immutable `Registry`" architecture unchanged**.

### R13 Eliminate Per-RPC `Env.bootstrap` Full-Store Scans (Closed)

- **Original problem (measured)**: `RpcServer.handleJsonRpc` called `Env.bootstrap(reg, store, uid, acl)` on every request, performing **2,195 `JdbcStore` calls (2,143 `get` + 52 `ids`)** and ~462.52 ms of steady-state bootstrap per RPC (`docs/BENCHMARK.md` §3 before R13). The pool reused connections correctly (`borrow=122, return=122`), so the cost was call count, not connection creation.
- **Implemented**:
  1. `BootstrapLedger` (instance-scoped to `RegistryManager`, no static mutable state) records settled `(Registry, Store)` pairs; `RpcServer`, `WebApp`, `WebClientProtocol`, `AddonRouter` and `ModuleManager` pass it to `Env.bootstrap`, so a generation's defaults/computes are settled once per store locally and every new generation re-settles.
  2. `Store.getAll(model, ids)` adds batch reads implemented by `MemoryStore` and by `JdbcStore` with one parameterised `SELECT id, data ... WHERE model=? AND id IN (...)` per 500-id chunk; `Env.bootstrap` backfills defaults from `store.getAll` with `putWithOld` undo snapshots.
  3. `Env` uses operation-scoped batched prefetch (cleared on operation exit and on rollback) for `search`, `searchCount`, `searchRead`, `readGroup`, batched `read(ids, fields)`, `write` and `unlinkCascade`, so domain evaluation and row access reuse fetched rows without stale reads across operations.
- **Evidence**: `features/rpc.feature` ("Settle each registry generation once per store across JSON-RPC requests") + `RpcBddTest.rpcSettlesGenerationOncePerStore`; `ConnectionPoolTest.jdbcStoreBatchGet` verifies one parameterised SQL statement for 20 rows; `./run-tests.sh` 635 Java / 96 JS PASS; `docs/BENCHMARK.md` §3 records a 45–342x JdbcStore speedup (418–580 ms → 1.4–9.7 ms per RPC).
- **Remaining gap**: `Env.unlinkCascade` still calls `store.ids(model)` per model per deleted record for referential integrity; this is the main contributor to `unlink_batch_10` (9.657 ms vs Odoo 19's 3.424 ms) and a candidate for a later hoisted cascade pass.

### R1 Immutable / Copy-on-Write Rows (Closed)

- **Original problem**: `MemoryStore.get` copied the entire row with `new LinkedHashMap<>(rec)` so `Env` could stage and undo edits; reading one field of a 211-column row copied 211 entries on every lookup.
- **Implemented**:
  1. `Store` documents read-only row snapshots and adds `getField(model, id, field)` plus `immutableRows()`; stores whose rows are immutable let `Env` retain old rows directly in undo closures, while other stores get a defensive undo snapshot.
  2. `MemoryStore` publishes `Collections.unmodifiableMap(new LinkedHashMap<>(row))` snapshots on `put` and returns shared views from `get`/`getAll` without copying; `getField` reads the table directly without materialising a row.
  3. `Env.readRaw` uses `Store.getField` for uncached single-field reads; all five in-place row mutations (`bootstrap` default backfill, `write` local and delegated links, `flush` computes, `unlinkCascade` set-null) now copy-on-write via `putWithOld`/`put`, keeping undo semantics intact.
- **Evidence**: `StoreCrudTest.immutableRowsAndGetField`, `StoreCrudTest.undoWithImmutableRows`, `ConcurrencyTest.defensiveRowCopy`, `ConcurrencyScalingBddTest.defensiveCopy`, `features/concurrency_scaling.feature`; full suite 639 Java / 96 JS PASS; `docs/BENCHMARK.md` §4 records materially lower `search_read_limit_100` and `search_count` latency on `jodoo-mem`.

### R2 Precomputed Write-Time Tables (Closed)

- **Original problem**: `validateRequired` traversed every field of the model, `unlinkCascade` scanned all models × fields for incoming references, and `flush` selected the minimum-rank key from `todo` on each round (`src/jodoo/core/orm/Env.java`). `Registry` already precomputed `triggers`, `reverseTriggers`, `proxyEdges` and `crossTriggers` for `queueTriggers`.
- **Implemented**: `Registry.buildWriteTimeTables` publishes immutable `requiredFields(model)` and `incomingReferences(model)` tables during `compose` (after delegation expansion), keeping generation isolation. `Env.validateRequired` uses `requiredFields`, and `Env.unlinkCascade` uses `incomingReferences` instead of scanning all models × fields. Old generations retain their own tables.
- **Evidence**: `EvolutionTest.precomputedWriteTimeTablesTrackGenerations` verifies both tables track dynamic field publishes and old generations stay unchanged; `OrmTest.batchUnlinkCascadeConsistency` checks batch unlink id bounds and cascade/rollback consistency; full suite 640 Java / 96 JS PASS; `docs/BENCHMARK.md` §3 records memory-store `unlink_batch_10` 0.564 → 0.245 ms.
- **Remaining**: `unlinkCascade` still calls `store.ids(owner)` per referencing field per deleted record; an operation-scoped `ids` cache was trialled and reverted because frequent deletes invalidate it. Hoisting the cascade pass across all ids in a batch remains a candidate for a later change.

### R3 Lightweight Field Indexes (Closed)

- **Original problem**: `Env.search` and `Env.searchCount` always fetched `store.ids(model)` and evaluated `Query.match` row by row, even for selective equality domains.
- **Implemented**:
  1. `Store` adds `indexField`, `indexLookup` and canonical `indexKey` (collapsing numeric/Boolean/numeric-string equality consistently with `Domain.eq`), plus `NULL_KEY` for missing/null values.
  2. `MemoryStore` maintains per-`(model, field)` inverted index buckets, updated atomically inside `table.compute(id, ...)` on `put`/`delete` so index state follows committed row publication and `Env` undo log writes; `Env.bootstrap` declares eligible local stored fields and backfills existing rows on each generation.
  3. `Domain.candidates` extracts top-level `&` conjuncts of `=`, `==`, `=?` and `in` leaves on local indexed fields; `Env.candidateIds` uses that superset instead of `store.ids(model)` while still evaluating `Query.match` and record rules on every candidate. Unindexed operators (`ilike`, ranges, dot paths, `|`, `!`) conservatively fall back to full scans or intersection with indexed conjuncts.
- **Evidence**: `ExprDomainTest.indexedDomainCandidates` verifies zero `ids()` scans for indexed equality domains and exact results across writes, rollback and deletes; full suite 640 Java / 96 JS PASS; `docs/BENCHMARK.md` §4 records `jodoo-mem` `search_read_point_lookup` 0.160 ms vs 0.345 ms for a 300-row scan.
- **Remaining**: range/comparison predicate pushdown and ordered indexes are deferred to R4; `JdbcStore` now implements `indexLookup` via parameterised JSONB (see R4), while `FileStore` and overlay stores use the default `indexLookup` returning `null`.

### R4 JDBC Query Pushdown (Partially addressed)

- **Original problem**: `JdbcStore` stores `(model, id, data)` in a generic table; `getAll`, `ids` and `delete` operate per model with generic JSON rows, so `Env.search` and `Env.unlinkCascade` fetched whole-model id lists even for selective equality domains and reference checks.
- **Implemented**: `JdbcStore.indexField`/`indexLookup` implement the `Store` candidate index over JSONB using one parameterised `SELECT id FROM jodoo_record WHERE model=? AND ...` statement per lookup. String equality, null/absent fields, and numeric equality (number, boolean and parseable numeric-string JSON values matching `Domain.eq`) are covered; `d=0` conservatively falls back to a full scan because `Values.num` maps arbitrary text to 0. `Env.unlinkCascade` batches multi-id deletion through `Store.indexLookupAny` (overridden by `JdbcStore` with one parameterised `IN` statement per `(model, field)` chunk), so own `one2many` inverse fields and incoming `many2one`/`many2many` references are resolved in one query per field instead of one per deleted id, with COW set-null updates and grouped CASCADE recursion. Every candidate still passes exact row-value checks, `Query.match` / record-rule evaluation.
- **Why no index table**: a generic `jodoo_field_index` table maintained on `put`/`delete` was implemented and benchmarked first, then reverted: extra `DELETE`/`INSERT` statements per row raised JDBC `create_single` 2.667 → 5.137 ms and `unlink_batch_10` 9.657 → 20.734 ms because `Env` undo replay rewrites rows. The maintenance-free JSONB query avoids all write amplification.
- **Evidence**: `ConnectionPoolTest.jdbcFieldIndexPushdown` verifies parameterised SQL, zero full-table id scans on equality domains, and exact results across writes, rollback, deletes and a new generation; `ConnectionPoolTest.jdbcBatchedCascadeLookup` asserts at most 2 candidate queries for a 5-order/10-line batch unlink plus exact rollback of set-null cascades; full suite 649 Java / 96 JS PASS; `features/sql_injection.feature` remains green.
- **Remaining**: SQL `ORDER BY` / `rank` pushdown and full-model candidate scans. `Env.candidateRows` (`src/jodoo/core/orm/Env.java:784`) calls `store.getAllOfModel` for `JdbcStore`, so domain evaluation walks the cached row map of the whole model (O(N) in model size, fast at the 300-row benchmark scale); pushing complete prefix domains with `WHERE` + `LIMIT` + `ORDER BY` into SQL is the structural fix. Deferred deliberately: `JdbcStore` stores untyped JSON rows and uses PostgreSQL JSONB operators, while `Query.compare` coerces numbers/booleans/numeric strings and falls back to Java `Comparable`; pushing ordering into SQL requires field-type information from `Registry` plus dialect-specific null/numeric coercion that cannot be verified against the pure-JDK `FakeJdbc` driver. `PerformanceRegressionTest.jdbcAndMemoryDomainEquivalence` covers every supported `Domain` operator (`=`, `!=`/`<>`, `>`, `>=`, `<`, `<=`, `in`, `not in`, `like`, `not like`, `ilike`, `not ilike`, `=?`, `=ilike`), nested `& | !` prefix trees, dot paths, `id` pseudo-field ranges, and `searchRead` ordering (`amount_total desc, name asc`, dot-path and multi-key sorts); `PerformanceRegressionTest.jdbcAndMemoryParentStoreEquivalence` covers `child_of` / `parent_of` over a materialized `parent_path`.

### R5 Declaration Merging and Incremental Composition (Partially addressed)

- **Implemented**: `RegistryManager.mergeExtension` merges adjacent pure-extension deltas in `publish` when semantics are provably unchanged: identical `(module, inherit)` and abstractness, no method layers or `_inherits` delegates, no overlapping field names (which would require per-attribute `mergeField`), compatible `recName`, and no `recNamesSearch`. Fields and constraints are concatenated in order, so N consecutive `addField` calls produce one `ModelDef` instead of N; a method delta separates merges so `invokeSuper` layer chains stay intact.
- **Evidence**: `EvolutionTest.mergedDynamicDeclarations` asserts `declarativeDefs()` stays bounded across 8 + 3 field publishes separated by `addMethod`, with all field defaults, method dispatch and generation increments intact; full suite 644 Java / 96 JS PASS.
- **Old-generation boundary (implemented)**: `RegistryManager.isCurrent`/`requireCurrent` expose an observable current-generation boundary, pinned `Env` instances keep reading immutable older generations while `BootstrapLedger` holds them weakly (so an unreferenced generation is collectable), and `rollback` restores the exact prior generation. `EvolutionTest.oldGenerationLifecycleBoundary` asserts these invariants across publication, bootstrap settlement and rollback.
- **Remaining**: full incremental `compose` restricted to affected models; `Registry.compose` still recomposes all declarations per generation because compute rank topology, cross-model triggers, `_inherits` proxy edges and incoming reference tables are generation-global, so partial recomposition would need a dependency-closure invalidator to stay equivalent.

---

## 3. Database Layer and Odoo Runtime Compatibility (P1–P2)

These items close Odoo 19 runtime contracts that the current core does not provide. All are **Open recommendations** and must follow the unified gates in §9; none is a verified capability.

### R14 Odoo `decimal.precision` (`dp`) and Rounded Numeric Fields (P1, Closed)

- **Implemented**: `FieldType.MONETARY`, `FieldDef.digits` (inline decimal places or named precision), `precision` and `currencyField`; `Values.round` uses `BigDecimal`/`HALF_UP` and `FieldDef.fromMap` / `MetaModelCodec` / `ModelIntrospector` round-trip these attributes. `PrecisionService` resolves named precision from `decimal.precision` rows (Odoo base defaults on missing row) or `res.currency.decimal_places` for `MONETARY`, and `Env` applies rounding on `create`, `write`, `defaultGet` and computed assignment. `decimal.precision` is registered with `precision_get` / `get_precision` JSON-RPC methods and a `digits` range constraint.
- **Constraints**: pure JDK (`BigDecimal` / `RoundingMode.HALF_UP`), no Python runtime; precision changes do not retroactively rewrite stored rows (Odoo rounds at write/compute time); `Values.num` / `Domain.eq` numeric comparisons stay consistent with rounded values and `PerformanceRegressionTest.jdbcAndMemoryDomainEquivalence` passes.
- **Verification**: `features/orm.feature` scenarios for named precision lookup/fallback/validation, half-up rounding on create/write/compute and currency-based `MONETARY` digits; `features/rpc.feature` `precision_get` scenario; `DecimalPrecisionBddTest` registered in `TestSuite.CLASSES`; `./run-tests.sh` 661 Java / 96 JS PASS.

### R15 Odoo-Style DB Cursor (`sql_db.Cursor`) (P1, Closed)

- **Implemented**: `jodoo.core.store.Cursor` over a pooled JDBC connection exposes `execute`, `fetchone`, `fetchall`, `dictfetchall`, `mogrify`, `rowcount`, `autocommit` and `close`; `Store.cursor()` / `Env.cr()` / `CallContext.cr()` bind addon SQL to the active `Store.Tx` when one exists (env-bound cursors reject `autocommit` changes and never commit outside `Env`), while standalone cursors return the borrowed connection on `close`. `Cursor.validate` allows only one plain parameterized statement (SELECT/WITH/INSERT/UPDATE/DELETE), rejecting stacked statements, comments and placeholder mismatches. Direct cursor DML invokes `JdbcStore.invalidateAll()` so the coherent read cache never serves stale rows.
- **Constraints**: invariant 9 (`Store` implementations do not define transaction boundaries outside `Env`) and `features/sql_injection.feature` (hostile values remain bound parameters, `mogrify` produces escaped inspection literals only); fatal SQLState errors recycle the pooled connection.
- **Verification**: `features/orm.feature` and `features/sql_injection.feature` cursor scenarios; `DbCursorTest` (registered in `TestSuite.CLASSES`) exercises fetch/mogrify, pool return, fatal SQLState eviction, injection rejection, cache invalidation and transaction-bound cursors with `FakeJdbc` metadata support; `./run-tests.sh` 664 Java / 96 JS PASS.

### R16 Test-Only Connection Pool and Test Cursor (P1, Closed)

- **Implemented**: `test/jodoo/core/runtime/TestPool.java` and `TestCursor.java` live only in `test/`; `TestPool.fake` uses in-memory `FakeJdbc` with no network access and `TestPool.postgres` is opt-in behind an explicit JDBC URL. `TestCursor` pins one pooled connection, opens a transaction on first `execute`, mirrors the R15 `Cursor` API, exposes nested `savepoint()` with `SAVEPOINT` / `ROLLBACK TO SAVEPOINT` / `RELEASE SAVEPOINT`, rolls back the outer transaction on `close`, and invokes the store cache-invalidation callback on direct writes. `FakeJdbc` implements real savepoint snapshots in `TxState`.
- **Constraints**: no test helpers under production `src/` (`AGENTS.md` §4.1); default `./run-tests.sh` stays PostgreSQL-free; real-DB test pool requires an explicit URL.
- **Verification**: `features/orm.feature` `TestCursor` scenario and `TestCursorTest` (registered in `TestSuite.CLASSES`) assert nested savepoint rollback, outer teardown rollback, zero row leakage between consecutive cursors, one pinned connection, `Env.inTransaction` compatibility and `JdbcStore` cache invalidation; `./run-tests.sh` 666 Java / 96 JS PASS.

### R19 Multiple Databases (P2, Closed)

- **Implementation**: `DatabaseCatalog` with `Memory` and `Jdbc` (PostgreSQL `pg_database`) implementations exposing `list`/`exists`/`create`/`drop`, strict identifier allowlist `^[a-z][a-z0-9_]{0,62}$`, bound parameters for queries and quoted validated identifiers for DDL, plus `jdbcUrlFor` rewriting per-database JDBC URLs; `DatabaseManager` in `http` holds one isolated `Holder` (`Store`, `RegistryManager`, `ModuleManager`, `AclService`, `RpcServer`) per database bounded by `database.maxDatabases`, created lazily through an injected factory; `JodooServerMain` activates multi-db only when `server.dbName`/`server.dbFilter`/`server.dbList` is configured, with `--db-name`, `--db-filter`, `--db-list` CLI options and per-database pools/stores. Single-db startup is unchanged when none are set.
- **Constraints**: pure JDK JDBC (no third-party runtime dependency), `Env` still owns transaction boundaries, hostile database names rejected before registry lookup or DDL, no shared mutable `RegistryManager`/`Store` across databases.
- **Evidence**: `features/multi_database.feature`, `MultiDatabaseBddTest.java` (catalog CRUD + hostile names, isolated models/rows/stores, JDBC URL rewriting, pinned single-db compatibility) registered in `TestSuite.CLASSES`; full suite **722 Java / 99 JS PASS**.

### R20 `dbfilter` Database Selection and HTTP Routing (P2, Closed)

- **Implementation**: `server.dbFilter` (compiled once, bounded length, no lookarounds/backreferences) plus `server.dbList` and `server.dbName` pinning; `DatabaseManager.resolve` enforces allowlist, filter, list membership and catalog existence before returning a holder; `DatabaseManager.dispatch` resolves `db` from query, JSON-RPC `params.db` or authenticated session context and delegates `/web`, `/jsonrpc` and `/admin` to the selected holder's `RpcServer`; `/web/database/list`, `/web/database/selector`, `/web/database/create`, `/web/database/drop` exposed through `JodooServer`, with create/drop gated by superuser session when `server.authMode=user`; `RpcServer.sessionUid` exposes session uid for that guard.
- **Constraints**: regex compiled once and bounded; database names pass the R19 allowlist before registry lookup; no session bypass of `dbfilter`; HTTP/session boundary remains explicit (no implicit authentication).
- **Evidence**: `features/multi_database.feature`, `MultiDatabaseBddTest.java` (dbfilter allow/deny, static dbList, selector endpoints, per-request `db` routing to isolated stores, hostile name rejection, create/drop over HTTP, pinned single-db compatibility) registered in `TestSuite.CLASSES`; full suite **722 Java / 99 JS PASS**.

---

## 4. Odoo Platform and Semantics Expansion (P1–P2)

These are **Open recommendations** derived from `AGENTS.md` §5 and the Odoo 19 feature surface; none is an implemented or verified capability. All follow the unified gates in §9.

### R22 HTTP Authentication, Sessions and TLS (P1, Closed)

- **Implemented state**: `PasswordHasher` provides pure-JDK PBKDF2-HMAC-SHA256 with per-user 16-byte salt, 120,000 iterations and constant-time verification (`pbkdf2_sha256$iterations$salt$hash`); plaintext values are rejected. `SessionStore` issues opaque 64-hex server-side session ids with `HttpOnly; SameSite=Lax; Path=/` (+ `Secure` under TLS), expiry, explicit destroy and cookie parsing. `ServerConfig` / `JodooConfig` expose `server.authMode` (`none` default, `user` enforces sessions), `server.sessionTimeoutMillis`, `server.tlsEnabled`, `server.tlsKeystore`, `server.tlsKeystorePassword`. `RpcServer` and `JodooServer` pass the `Cookie` header through every HTTP path, serve `/web/session/authenticate`, `/web/session/get_session_info` and `/web/session/destroy`, and under `authMode=user` reject unauthenticated or forged-session requests with 401 on `/web/*` (except public shell/assets/view/login), `/jsonrpc`, `/admin` and addon controllers; requested uids are overwritten by the session uid on web routes and rejected when they differ on JSON-RPC, so `AclService` always sees the authenticated uid. TLS startup configures `HttpsServer` from an opt-in PKCS12 keystore.
- **Constraints respected**: pure JDK, no third-party libraries; no implicit elevation; no session bypass via `/admin` or `/jsonrpc`; `docs/BENCHMARK.md` records that reported benchmark timings use `authMode=none` and documents the added per-request session lookup when `authMode=user` is enabled.
- **Evidence**: `features/access_control.feature` (two auth scenarios), `HttpAuthenticationBddTest.java` (password hashing, session lifecycle/expiry/destroy, route auth and uid spoofing, real `JodooServer` cookie propagation across `/web`, `/jsonrpc`, `/admin`, TLS configuration guard) registered in `TestSuite.CLASSES`; full suite **688 Java / 96 JS PASS**.

### R23 `active` Archiving and `active_test` Context (P1, Closed)

- **Implemented state**: `Query.effectiveDomain` injects `['active', '=', true]` on models declaring an `active` field when `Query.activeTest` is unset or true, and `RpcServer.queryOf` / `CrudMethods.invoke` honour the `active_test` kwarg. `CallContext.context()` and `Env.withContext(Map)` now carry Odoo-style context across `withUser`/`withAcl`/`sudo` views sharing one `State`; `Env.search`/`searchCount`/`searchRead`/`readGroup` apply `context.active_test` only when the query did not set it explicitly, and `Env.create` applies `default_<field>` context values unless the payload overrides them. `RpcServer.handleJsonRpc` attaches `params.context` to the request `Env`.
- **Evidence**: `features/orm.feature` ("With-context propagates active_test and default field values"), `features/rpc.feature` ("JSON-RPC context propagates active_test and default field values"), `OrmTest.envWithContextPropagatesActiveTestAndDefaultValues`, `RpcBddTest.rpcContextPropagatesActiveTestAndDefaults`; full suite 654 Java / 96 JS PASS.
- **Remaining**: `WebClientProtocol` dataset calls do not yet forward `context` into `Env.withContext` (they pass `active_test` only via `Query`/kwargs); `name_search` / `default_get` RPCs arrive with R24.

### R24 Server-Side `onchange`, `default_get` and Naming RPCs (P1, Closed)

- **Implemented state**: `Env.nameGet` / `Env.nameSearch` (via `rec_name` / `_rec_names_search` and `active_test`) and `WebClientProtocol` `/web/dataset/onchange` were already present. `Env.defaultGet` now merges field `defaultValue` with context `default_<field>` (coerced, validated, filtered by `acl.visibleFields`), `Env.nameCreate` creates from `rec_name` and returns `[id, display_name]`, and `RpcServer.dispatch` exposes `default_get`, `name_create`, and `onchange` (delegating to `OnchangeService`) over JSON-RPC with the caller's `Env` and context.
- **Evidence**: `features/orm.feature` ("default_get and name_create honour field defaults and context"), `features/rpc.feature` ("JSON-RPC exposes default_get, name_create and onchange"), `OrmTest.defaultGetAndNameCreateHonourContext`, `RpcBddTest.rpcDefaultGetNameCreateAndOnchange`; full suite 656 Java / 96 JS PASS.
- **Remaining**: `OnchangeService` returns `{value, warning}` (no `domain` key); `WebClientProtocol` dataset GET query endpoints still do not forward `context` into `Env.withContext` (see R23 remaining); `name_search` operator parameter is currently fixed to `ilike`.

### R25 `read_group` and Hierarchical Domains (P1, Closed)

- **Implemented state**: `Env.readGroup` / `ReadGroup.execute` expose `groupby`, aggregates (`sum`, `avg`, `min`, `max`, `count`), `__count`, `__domain`, and `RpcServer.dispatch` serves `read_group`. `Domain` supports Odoo `child_of` / `parent_of` over self-referential `MANY2ONE` chains (cycle-safe BFS, inclusive of roots, root/array values, `active_test` and record rules applied by `Env`), with `Reader.ids(String)` in the `expr` SPI and non-relational or non-self-referential fields failing fast. Odoo `_parent_store` is now materialized: models declaring a `parent_path` CHAR field plus a self-referential `parent_id` MANY2ONE maintain `parent_path` on create, reparent (subtree rewrite with cycle rejection), unlink (SET_NULL root recomputation) and undo rollback; `Domain.hierarchy` uses `parent_path` prefix matching as a fast path and falls back to BFS when paths are missing.
- **Evidence**: `features/orm.feature` ("child_of and parent_of evaluate self-referential hierarchy domains", "Materialized parent_path tracks hierarchy mutations and accelerates child_of and parent_of"), `ExprDomainTest.childOfAndParentOfHierarchyDomains` / `parentStoreMaintainsPathAndFastHierarchy`, `PerformanceRegressionTest.jdbcAndMemoryParentStoreEquivalence` (child_of/parent_of JDBC vs MemoryStore equivalence matrix); full suite **683 Java / 96 JS PASS**.
- **Remaining**: SQL pushdown of `read_group` and hierarchy predicates (`parent_path LIKE ...`) into `JdbcStore` is tracked under R4.

### R26 `mail.thread`, Chatter and Activities (P1, Closed)

- **Implemented state**: `addons/mail` is a real installable addon (`code`, `data`, `security`) wired into `AddonPackage`/`ModuleManager` via `MailModels implements AddonCode`, including the `mail.thread` abstract mixin (`AddonCode.ModelSpec` now carries an `abstractModel` flag so addon code can declare mixins). `MailDefs` declares `mail.message`, `mail.followers`, `mail.activity.type`, `mail.activity` and the mixin methods `message_post`, `message_subscribe`, `message_unsubscribe`, `activity_schedule`, `message_track`; `action_done`/`action_cancel` transition activity state. `MailService` writes every message, follower tombstone and activity through `Env`, so chatter participates in undo/commit and ACL, derives `author_id` from the authenticated `res.users` partner, computes `date_deadline` from `days_to_deadline`, and records old/new values for tracked diffs. Follower unsubscription deactivates (`active=false`) rather than deleting tombstones, and re-subscription reactivates them. `Domain` now implements Odoo implicit AND (`[A, B, C]` ≡ `['&', '&', A, B, C]`, implicit AND binding outermost) in both `parseDomain` and `parseDomainCandidates`, so three-leaf chatter domains evaluate every term and use indexed candidate intersection.
- **Constraints respected**: no filestore or SMTP dependency in the core; no Python template evaluation; all chatter writes go through `Env` (no implicit `sudo()`); `security/ir.model.access.csv` declares model-level permissions with `perm_unlink=0` on `mail.message`.
- **Evidence**: `features/orm.feature` (five chatter scenarios plus addon installation), `MailThreadBddTest.java` (post with subtype and author, tracked diffs with rollback, follower tombstone/reactivation, activity lifecycle, `ModuleManager` install/uninstall of the `mail` addon), `ExprDomainTest.implicitAnd`; full suite **694 Java / 96 JS PASS**.
- **Remaining**: automatic `_track_` diff generation on `Env.write` and the webclient form chatter widget are not wired yet; tracked diffs are currently produced by `message_track` from explicit snapshots. Notification bus fan-out is tracked under R30.

### R27 `ir.sequence` Formal Numbering (P2, Closed)

- **Implemented state**: `SequenceDefs` declares `ir.sequence` and `ir.sequence.date_range` (registered via `RegistryPresets.withIrModels`/`withResModels`), with `company_id` attached by `ResDefs.sequenceCompany()` when res.* is enabled. `SequenceService` implements `next_by_code` / `next_by_id` with prefix/suffix date placeholders (`%(year)s`, `%(y)s`, `%(month)s`, `%(day)s`, `%(doy)s`), zero padding, `number_increment`, company-scoped code selection via R18 `allowed_company_ids`, and automatic yearly `ir.sequence.date_range` creation. Invalid definitions are rejected by `_check_sequence` before changing `generation`. `Store.nextSequence(name, increment)` allocates atomically on `JdbcStore` via one `jodoo_named_seq` upsert on a dedicated auto-commit connection and on `MemoryStore` via `AtomicLong`; `number_next_actual` is reflected as a monotonic display field. `RpcServer.dispatch` exposes `next_by_code` / `next_by_id`.
- **Constraints respected**: gap-preserving non-transactional allocation matching `JdbcStore.nextId` (rolled-back `Env` work never reuses a number); bound SQL parameters and no per-sequence DDL; no change to `SqlInjectionBddTest` sequence-name validation.
- **Evidence**: `features/orm.feature` (three `ir.sequence` scenarios), `IrSequenceBddTest.java` (formatting/increment, definition validation, year rollover, company scoping, two-JdbcStore concurrent uniqueness + rollback gap, JSON-RPC `next_by_code`) registered in `TestSuite.CLASSES`; full suite **681 Java / 96 JS PASS**.

### R28 Internationalization (`res.lang`, inline field translations and catalogs) (P2, Closed)

- **Implementation**: `FieldDef.translate` (builder and `fromMap`); per-record translations stored inline on the record row as `<field>__trans: {lang: value}` via `Env.inlineTranslation` / `Env.writeTranslation` (no `ir.translation` row table, no join or lookup query on reads, undo/commit coherent with the record); `I18nService` pure JDK catalog parser for JSON and `.po` files under `addons/<addon>/i18n/`, cached per `Registry` generation (so a generation change reloads catalogs), plus `gettext`, `translateField`, `selectionLabel`, `writeField`, `loadLang`, `exportTerms`, `reload`; `Env.withContext(lang=...)` resolves translated `CHAR`/`TEXT`/`HTML` values with English source fallback; `ModelIntrospector.fieldsGet` translates field labels and `[key, label]` selection options; `RpcServer` dispatches `load_lang` / `export_terms` / `translate` and propagates `lang` from `/web/session/authenticate` into session context.
- **Constraints**: pure JDK parser, no third-party i18n library; record translations live with the record in `Store` for direct read efficiency, reusable catalogs live in the generation-scoped cache; English remains the fallback language for all code, comments, and labels; ACL and field-group visibility remain enforced by `AclService`.
- **Evidence**: `features/i18n.feature` (4 scenarios), `I18nBddTest.java` (language fallback + JSON/PO catalogs, inline translation map and rollback, `fields_get` translation with ACL field-group hiding, generation-change catalog reload) registered in `TestSuite.CLASSES`; full suite **711 Java / 99 JS PASS**.

### R29 Import/Export and Automated Actions (P2, Closed)

- **Implementation**: `CsvService` pure JDK RFC 4180 parser/formatter with `csv_import` / `csv_export` RPCs, `id` and `.id` xmlid column matching, typed coercion, Env-bound atomic transaction (`beginTransaction`/`commitTransaction`/`rollbackTransaction` and fixed `rollback` txDepth reset), dry-run rollback and per-row error reporting; `base.automation` (`name`, `model_id`, `trigger`, `trigger_field_ids`, `action_id`, `active`, `sequence`) with `AutomationHook` declared in `meta`/`CallContext` so `Env` fires `on_create`/`on_write`/`on_unlink` after CRUD without importing `ir`; `AutomationService` executes `ir.actions.server` on the caller's Env (no implicit sudo), with active-action cycle guard and depth-5 reentry bound, and `skip_automation` context bypass.
- **Constraints**: no third-party CSV/XLSX library (XLSX deferred to R31); automation runs through `Env` and `AclService` (no implicit `sudo()`), bounded rerun depth, and no Python `state=code` execution.
- **Evidence**: `features/import_automation.feature` (5 scenarios), `ImportAutomationBddTest.java` (CSV round trip with quoted values/xmlids, dry-run and error rollback, create/write/unlink triggers with field filtering, cycle guard, depth bound, ACL-denied automation) registered in `TestSuite.CLASSES`; full suite **717 Java / 99 JS PASS**.

### R30 HTTP Realtime / WebSocket Bus (P1, Closed)

- **Implemented state**: `bus.bus` (`BusDefs`) and `BusService` provide Odoo-style `send_message` / `send_notification` with canonical `database`, `["res.users", uid]` and `["res.partner", pid]` channels, explicit per-uid channel authorization, id-ordered `poll` with `last`/`limit`, and live delivery to authorized local subscribers. Cross-process fan-out uses `BusSignal`: `JdbcStore.busSignal()` reuses its PostgreSQL `LISTEN/NOTIFY` listener with a dedicated `jodoo_bus_message` channel carrying only the sender token (peers re-read `bus.bus` rows instead of passing arbitrary payloads through SQL NOTIFY). `WebSocketServer` is a pure-JDK RFC 6455 server on a dedicated `ServerSocket` with handshake key validation, mandatory client masking, 7/16/64-bit frame lengths, `maxFrameBytes`, ping/pong and stale-connection cleanup, close 1002 on protocol errors, and `subscribe`/`unsubscribe`/`poll` commands; `/longpolling/poll` provides an Odoo-compatible HTTP fallback using the same auth and channel rules. `ServerConfig`/`JodooConfig` add six `bus.*` keys (all disabled by default); `/web/session/get_session_info` advertises `busPort` to the browser, and `sdk.RealtimeBus` in `addons/web/static/sdk/bus.js` connects over WebSocket with automatic long-polling fallback, emitting `realtime` events and reloading the active view on `record_update`/`reload` notifications.
- **Constraints respected**: no third-party WebSocket library; `java.net.http.WebSocket` is used only in tests as a client; `bus.enabled=false` leaves single-db startup and benchmark timings unchanged; `authMode=user` binds WebSocket and long-polling channels to the session uid and rejects uid spoofing/cross-user channels; no cross-user or cross-database subscription.
- **Evidence**: `features/realtime_bus.feature` (eight scenarios), `RealtimeBusBddTest.java` (channel auth, send/poll, local + peer fan-out, long-poll wait and 401/403, RFC 6455 handshake/notify/ping/close, hostile handshake/unmasked/oversized frames, default-off guard), `test/js/realtime-bus.test.js` (WebSocket subscribe/deliver, long-polling fallback, close fallback); full suite **702 Java / 99 JS PASS**.
- **Remaining**: automatic `bus.send_notification` triggers on `Env.write` / chatter posting are not wired yet; record-update notifications are posted explicitly by callers.

### R31 Additional P2 Completeness Gaps (Open)

- **Attachment filestore and serving**: `addons/base` `ir.attachment` filestore storage, SHA-1 collision GC, `checklist` cleanup, `ir.http` streaming, `public`/group access filtering, and HTTP upload (`_from_request_file`).
- **IR metadata completeness**: `ir.ui.menu` `res.groups` visibility and `web_icon_data`, `ir.ui.view` `arch_fs`/translation/postprocess, and `ir.model.fields.groups` as an M2M relation instead of comma-separated text.
- **Currency and webclient pipeline**: `res.currency.rate` conversion with date/company scoping and company currency fallback; server-side QWeb asset pipeline, `type="action"`/`type="url"` buttons, and attachment upload/download in the webclient.
- **Runtime operations**: cross-process `JobQueue` claiming with `FOR NO KEY UPDATE SKIP LOCKED` (also R10 remaining), `JodooConfig` hot reload, CLI argument parser, YAML/JSON/TOML config formats, and secret masking.

### R32 Flex Field: Oracle-Style Flexfields and Revision-Safe Odoo `property.definition` / JSON `properties` (P2, Closed)

- **Implemented state**: one declarative layer over `Registry` / `FieldDef` / `Store` with all four mechanisms:
  1. **Key Flexfield**: `flex.structure` / `flex.structure.revision` / `flex.combination` with immutable structure revisions, ordered typed segments (`char`, `text`, `integer`, `float`, `boolean`, `date`, `selection`), `list:` or comodel value sets, optional R14 decimal digits, canonical combination keys and uniqueness; `flex.combination` is an `immutable` model (`ModelDef.immutable` enforced by `Env.write`/`Env.unlink`), so historical `combination_id` references never change meaning.
  2. **Descriptive / Odoo properties**: `flex.definition` publishes monotonically numbered container revisions with typed attributes, defaults and value sets; `flex.property.bucket` stores child values bucketed by `(container, child, revision, context_key)` instead of a flat map. `readProperties` merges the active definition with its matching bucket; switching definition or context only changes the read view and never deletes prior buckets. `readPropertiesAsOf` and `restoreBucket` keep earlier buckets auditable and restorable.
  3. **Definition evolution**: `evolveDefinition` validates atomic `rename` / `retype` / `drop` migrations across all active buckets before advancing the revision; dropped or orphaned values are archived as tombstones rather than deleted; failed migrations leave `generation` and all buckets unchanged.
  4. **Company-dependent JSON**: `FieldDef.companyDependent` and `flex.company.value` store `{company_id: value}` with global `"0"` fallback; `Env.defaultGet` resolves company-dependent fields using R18 `allowed_company_ids` priority, and `setCompanyValue` rejects companies outside the caller's allowed set.
- **Constraints respected**: pure JDK over the generic `Store` (no per-structure tables or DDL); typed whitelist coercion via `Values` with `Values.round` for declared digits; all writes go through `Env` (undo/commit, ACL and `CompanyService` checks); definition revisions and historical buckets are append-only; invalid definitions or failed migrations leave `generation` and stored values unchanged.
- **Evidence**: `features/flex_field.feature` (five scenarios), `FlexFieldBddTest.java` (canonical combinations and immutability, context/definition bucketing and restore, atomic migrations with tombstones, company/global fallback via `defaultGet`, invalid-definition isolation) registered in `TestSuite.CLASSES`; full suite **707 Java / 99 JS PASS**.
- **Remaining**: the application scenarios (analytic distribution models, Oracle key flexfield UI, `project.project` property definitions) are supported by these core mechanisms but are not shipped as dedicated business addons; SQL JSONB GIN indexes for large property buckets are not added.
- **Application scenarios** (concrete workloads the four mechanisms must serve):
  - **Odoo analytic account distribution (primary multi-dimensional case)**: `account.analytic.plan` defines an independent dimension (project, department, region, cost centre) with parent/subplans, company scope, and applicability (`optional` / `mandatory` / `unavailable`); `account.analytic.account` supplies the segment values; journal and invoice lines carry `analytic_distribution` JSON mapping analytic account ids to percentages, with each plan summing to 100% independently so a line can be split across several plans at once. Analytic distribution models prefill those percentages from account prefixes, partner, product/category, company and sequence. In R32 terms: plans + accounts are Key Flexfield structure revisions + value sets (mechanism 1), `analytic_distribution` is a revision-safe JSON attribute set on the line (mechanism 2), distribution models supply context defaults (mechanism 2), and company-scoped plan/account applicability uses company-dependent resolution (mechanism 4) with R18 `allowed_company_ids`. Revision bucketing avoids Odoo's orphaned-key problem when a plan or account definition changes and keeps historical posting distributions readable and auditable.
  - **Container-driven document attributes**: Odoo `property.definition` / `Properties` on `project.project` → `project.task`, or per-document-type custom fields on sales/CRM records, where each container publishes its own attribute set and child values must survive definition switches.
  - **Oracle-style accounting key flexfields**: canonical combination of company / cost centre / natural account / product segments referenced by `combination_id` from journal lines, with immutable structure revisions so historical entries keep their meaning.
  - **Company-dependent statutory attributes**: per-company tax, currency, reporting or localized attributes stored as `{company_id: value}` with company-to-global fallback, distinct from per-container property sets.

---

## 5. AI Agent Runtime (P2)

### R21 Built-in LLM-Agnostic Agent Runtime (P2, Open)

- **Current state**: no MCP, LLM, or agent code exists in `src/`; `JodooConfig` / `ServerConfig` have no AI settings, `Registry` has no tool registry, and `JodooServer` only handles inbound HTTP. The deterministic execution surface an agent needs already exists in `Env`, `meta.Call`, `AclService`, `ServerActionService`, and `RpcServer.dispatch`.
- **Recommendation**: add a `jodoo.core.agent` package with dependency direction `agent` → `meta`/`orm`/`expr`/`config`/`http` (no reverse imports; `store`/`config` remain leaves):
  1. `ModelProvider` SPI implemented with pure JDK `java.net.http.HttpClient` against an OpenAI-compatible `/chat/completions` endpoint, configured by `JodooConfig` properties (`ai.enabled`, `ai.provider.endpoint`, `ai.provider.model`, `ai.provider.apiKey`, `ai.provider.timeoutMillis`); disabled by default with no implicit network egress.
  2. `ToolRegistry` and `Tool` descriptors generated from `Registry` models, exposing typed deterministic tools (`search_read`, `read`, `create`, `write`, `unlink`, `get_action`, `get_view`, `execute_server_action`, plus read-only metadata introspection). Every tool call constructs `Env.bootstrap` with the caller's uid/context and goes through `AclService` (invariant 22) and `Env` undo/commit (invariant 9); no tool bypasses `Env` to write `Store`.
  3. `AgentLoop` with bounded iterations (`ai.maxIterations`), per-run timeout, tool-call JSON validation against an allowlist, cancellation, and error surfacing as `Result`. Model output is untrusted data only: no `safe_eval`, no Python interpreter, no dynamic class loading, no code execution.
  4. Run transcript (`ai.agent.run` / `ai.agent.message` or an equivalent `Store`-backed audit log) persisted through `Env` so runs are inspectable and replayable; optional business-facing `ai.agent` / `ai.tool` declarations live in `addons/` rather than `src/jodoo/core/` (invariant 6), with `/jsonrpc` or `/admin` entry points to start and inspect a run.
- **Constraints**: invariant 5 (pure JDK, zero third-party runtime dependencies); invariant 1 (no model class generation or bytecode enhancement); invariant 22 (no implicit permission elevation — `sudo()` only through an explicit server-side tool policy); security regressions including `SqlInjectionBddTest` and `WebClientBddTest` stay green; `./run-tests.sh` must never make an external network call (tests inject a fake `ModelProvider`).
- **Acceptance**: `.feature` scenarios for tool-schema generation from `Registry`, ACL-denied tool call, bounded loop and timeout, hostile/malformed model output rejected, fake-provider multi-step tool orchestration with `Env` rollback on failure, transcript persistence, and disabled-by-default configuration; Java BDD cases registered in `TestSuite.CLASSES`; full `./run-tests.sh` PASS.

---

## 6. Semantic Gap Recommendations (P1–P2)

Remaining gaps below are explicitly documented in `AGENTS.md` §5. R6 and R9 are closed and retained here as completed baselines. The recommended sequence is "close the boundaries of already-declared contracts first, then introduce new security/transaction semantics".

### R6 Cross-Model Dot-Path Dependency Triggering (Closed)

- **Implemented state**: `Registry.addCrossTriggers` and `addRankEdges` parse multi-hop `m2o` dotted `depends` paths such as `partner_id.name`, register reverse `m2o` cross-triggers and rank edges, and reject dependency cycles during `Registry.compose`; onchange evaluation of dotted paths is also covered.
- **Evidence**: `features/orm.feature` ("Computed fields follow dotted dependencies across related models"), `features/webclient.feature` (onchange dotted paths), `ComputeDependencyTest.java`, `ComputeConstraintTest.java`.

### R17 Transient Models (`TransientModel`) (P1, Closed)

- **Implemented**: `ModelDef.transientModel` / `transientMaxHours` / `transientMaxCount` (Odoo `_transient`, `_transient_max_hours`, `_transient_max_count`) compose into `Model` and project onto `ir.model` (`transient` column) and `ModelIntrospector`. Transient models automatically receive a `create_date` field (stamped on `create`) and an `_transient_vacuum` method; `Env.transientVacuum(model, nowMillis)` deletes expired rows by age and oldest rows beyond the count limit via `Env.unlink`, preserving `ondelete` cascades, undo rollback, `JdbcStore` cache and `LISTEN/NOTIFY` invalidation. `AclService.ruleDomain` explicitly skips `ir.rule` for transient models while model/field ACL stay enforced. Existing `ResDefs` wizard models remain explicitly opted out of transient lifecycle.
- **Constraints**: transient rows live in the generic `Store` (no per-model tables); vacuum runs through `Env` so `JdbcStore` cache and `LISTEN/NOTIFY` invalidation remain coherent; wizard models in `ResDefs` are not silently reclassified.
- **Verification**: `features/orm.feature` transient scenarios and `TransientModelBddTest` (registered in `TestSuite.CLASSES`) cover declaration/meta projection, age/count vacuum with cascading lines, normal-model isolation, ACL rule skip and rollback on failed vacuum; `./run-tests.sh` 670 Java / 96 JS PASS.

### R7 Symmetric `MANY2MANY` Inverse Synchronization (Closed)

- **Boundary**: `MANY2MANY` remains an in-row sorted id list in the JSONB-style `Store`; symmetric inverse synchronisation is opt-in for fields declaring an explicit `inverse` on a comodel `MANY2MANY` field pointing back to the owner model. No relation table or per-model DDL is introduced, and `unlink` continues to rely on `Registry.incomingReferences` with `SET_NULL`/`CASCADE`.
- **Implemented**: `Env.syncMany2ManyInverse` computes added/removed target ids on `create` and `write`, then calls `Env.adjustMany2ManyInverse` which updates the inverse id list idempotently in sorted order through `Env.put` (so `Env` undo restores both sides on rollback) and queues compute/constraint triggers. Fields without an explicit `inverse` keep their existing one-directional semantics.
- **Evidence**: `features/orm.feature` ("Explicit many2many inverse fields stay symmetric on writes, unlink and rollback") + `OrmBddTest.ormSymmetricMany2ManyInverse` cover additions and removals from both sides, idempotence, rollback and `unlink`; full suite 642 Java / 96 JS PASS.
- **Remaining**: `relation` / `column1` / `column2` relation-table semantics for very large relation sets remain outside this in-row boundary.

### R8 Module Uninstall Data Cleanup Semantics (Closed)

- **Implemented**: `ModuleManager.uninstall` now performs owned-model row cleanup and `data`-created row cleanup through `Env.unlink` inside one `Env.inTransaction`, so `ondelete` propagates to external references (`RESTRICT` aborts, `CASCADE` deletes, `SET_NULL` clears). Declaration uninstall (`manager.setModuleDefs`) runs inside the same transaction; any failure rolls back the row deletions through the `Env` undo log and restores the previous registry generation via `manager.rollback`. Reverse-dependency protection and `installedData`/`installed` updates remain unchanged.
- **Boundary**: `ModuleHook.uninstall` hooks run before the cleanup transaction and are not rolled back by it; dangling comodels in remaining declarations are still rejected by `Registry.validate`, so a module owning a model still referenced by another model's declaration cannot be uninstalled until that declaration is removed.
- **Evidence**: `features/modules.feature` ("Uninstall propagating ondelete across external references") + `ModulesBddTest.uninstallPropagatesOndeleteToExternalReferences` cover `SET_NULL`, `CASCADE`, `RESTRICT` abort, unchanged generation, module state and restored rows; full suite 643 Java / 96 JS PASS.

### R9 ACL and Record Rules Boundary Design (Closed)

- **Implemented state**: `AGENTS.md` §3 invariant 22 defines the three-layer access control boundary; `AclService` enforces default-deny `ir.model.access` model rights, `FieldDef.groups` / `ir.model.fields.groups` visibility, and `ir.rule` `domain_force` record rules (global AND, group OR) through an internal root `Env`, with `uid == 1` / `Env.sudo()` bypass sharing transaction state and `AccessError` reporting uid, mode, model and granting groups. `RpcServer` attaches `AclService` automatically when `resModels=true`, and `Env.withUser`/`withAcl` expose the identity view.
- **Evidence**: `features/access_control.feature`, `features/webclient.feature` ("Web endpoints enforce ACL, field groups and record rules consistently", "My Profile requires an explicit matching uid and rejects privileged fields"), `AccessControlBddTest.java`, `AclServiceTest.java`, `WebClientBddTest.java`, `WebClientProtocolTest.java`.

### R10 Coordination Between `Env` Undo Log and JDBC Transactions (P2, Partially Addressed)

- **Current state**: `Store.Tx`/`Store.openTransaction` lets `Env` drive an optional database transaction from its undo-log boundary. `JdbcStore` pins one pooled non-auto-commit connection per active thread transaction, so all `create`/`write`/`unlink`/read operations inside one `Env` transaction share it; nested `inTransaction` commits once at the outermost depth; on failure `Env.rollback()` closes/rolls back the database transaction first and then replays the undo log in reverse. `ConnectionPool.release` restores `autoCommit` defensively and `PooledConnection` detects fatal SQLState errors on derived statements so broken transaction connections are evicted and replaced.
- **Cross-process allocation**: `JdbcStore.nextId` executes one atomic `INSERT INTO jodoo_seq ... ON CONFLICT (model) DO UPDATE SET last_id = jodoo_seq.last_id + 1 RETURNING last_id` on a dedicated auto-commit connection, so independent JVMs never allocate duplicate ids and rolled-back transactions leave non-transactional sequence gaps; `JdbcStore.put` uses `INSERT ... ON CONFLICT (model, id) DO UPDATE SET data = excluded.data` plus an atomic max-sequence upsert inside the active `Store.Tx`.
- **Evidence**: `features/orm.feature` ("JDBC transactions commit and roll back atomically with the Env undo boundary", "JDBC id allocation stays atomic across independent stores sharing one database"), `ConnectionPoolTest.jdbcTransactionIsolationWithEnv` (cross-connection isolation, nested commit depth, constraint rollback, fatal-connection recovery), `OrmBddTest.ormJdbcTransactionBoundary`/`ormCrossProcessJdbcSequence`/`ormJdbcRevisionConflict` (40 concurrent ids across two stores/pools, 0 duplicates, no gaps beyond one rolled-back allocation); full suite 650 Java / 96 JS PASS.
- **Remaining**: transaction-start snapshot version tracking / `SELECT ... FOR UPDATE` row locking for long-running cross-process transactions; current revision capture happens immediately before each row write, so id allocation, row upserts and short-window write conflicts are already atomic.

### R18 Multi-Company Semantics (P2, Closed)

- **Implemented state**: `allowed_company_ids` is validated on `Env.withContext` (including JSON-RPC `params.context`) as a non-empty, duplicate-free subset of the caller's `res.users.company_ids`; `CompanyService.allowedCompanyIds` / `currentCompany` resolve the active company list and `env.company`. `Env.withDefaultContext` and `Env.defaultGet` default `company_id` on company-bound models from the first allowed company for non-superusers or explicit `allowed_company_ids`, while explicit values and `default_company_id` still win. `CompanyService.checkCompany` enforces Odoo `check_company` consistency on `create`/`write` for ACL-enforced environments: explicit `company_id` must be in `allowed_company_ids`, existing record companies cannot change, and `MANY2ONE` references to company-bound comodels must share the row's company; `context.check_company = false` and `sudo()` / `uid == 1` bypass explicitly. `AclService.Context` now carries `allowedCompanyIds`, `parseDomain` substitutes `allowed_company_ids` in `domain_force`, and `env.company` (`user.company_id.id`) follows `allowed_company_ids[0]` while `company_ids` remains the user's full membership.
- **Constraints respected**: no implicit permission filtering outside `AclService` (invariant 22); `sudo()` and `uid == 1` bypass remain explicit; superuser company switching does not weaken `ir.model.access` or `ir.rule` semantics; `ResDefs` and `AclService` tests stay green.
- **Evidence**: `features/access_control.feature` (six multi-company scenarios), `MultiCompanyBddTest.java` (company-defaulted creation and `default_get`, subset validation with unchanged generation, `allowed_company_ids` / `user.company_id.id` record-rule switching, cross-company reference and company-change rejection with `check_company = false`, sudo bypass), registered in `TestSuite.CLASSES`; full suite **675 Java / 96 JS PASS**.

---

## 7. Engineering Recommendations (P2–P3)

### R11 Target Package Migration and Coupling Removal (P2, Closed)

- **Current state**: the flat `src/jodoo/core/` root package is empty — all production classes live in `store`, `config`, `meta`, `expr`, `orm`, `runtime`, `http`, `worker`, `module`, `ir`, `res`, `web` with **0 inter-package cycles**. `store` and `config` are dependency-free leaves; `meta` depends only on `store`; `expr` depends only on `meta`/`store`; `orm` on `expr`/`meta`/`store`; `runtime` on `config`/`meta`/`store`. Inversions: `expr.Reader`, `Store.Tx`, `MetaModel.RecordOps` + `orm.EnvRecordOps`, `meta.Call`/`meta.CallContext`, `meta.ServerActionHandler` extended by `ir.ServerActionHandler`, `meta.BootstrapLedger`, and `http.RegistryPresets` for opt-in `ir`/`res`/`worker` model families.
- **Evidence**: incremental steps each followed by `./run-tests.sh` — **649 Java / 96 JS PASS, 0 FAIL**; package import audit reports 0 cycle pairs; `AGENTS.md` §2 and §6.1 class maps and dependency directions updated.
- **Remaining**: none.

### R12 Repeatable In-Repo Performance Regression Cases (P3, Closed)

- **Current state**: all 14 mechanism documents under `docs/` are written and registered in `docs/README.md` §2 (§3 is empty). `scripts/bench_vs_odoo.py` + `docs/BENCHMARK.md` provide a repeatable live-server comparison against Odoo 19 with recorded results and raw JSON output. `test/jodoo/core/perf/PerformanceRegressionTest.java` (registered in `TestSuite.CLASSES`) adds two deterministic, wall-clock-free regressions: `storeCallBounds` counts store calls through `CountingStore` across bootstrap settlement, batched reads, indexed equality search, bounded writes, batch unlink and generation backfill; `jdbcAndMemoryDomainEquivalence` compares `JdbcStore` and `MemoryStore` on search and `searchCount` over an operator, prefix-tree and dot-path domain matrix.
- **Evidence**: `./run-tests.sh` passes with 646 Java / 96 JS cases and 0 failures; no wall-clock thresholds, no writes to `src/` or `main/`, no production baseline commitments.
- **Remaining**: keep `docs/BENCHMARK.md` current on each measured production change; extend the equivalence matrix when additional domain operators or SQL `ORDER BY` pushdown land (R4).

---

## 8. Directions Explicitly Not Recommended

The following directions conflict with the project's positioning or existing invariants and **are not evolution options**:

1. **Generating model Java classes, introducing bytecode enhancement, or embedding a Python interpreter**: violates `AGENTS.md` §3 invariants 1 and 5; method-layer chains are measured at tens of nanoseconds, which is not a reason to replace the architecture.
2. **Serializing Java method bodies into the `ir.model*` meta-model**: violates invariant 11; compute rules should continue through the `Expr` DSL, and business methods are injected as in-process `Method` functions.
3. **Writing business models such as sales/purchase/inventory into `src/jodoo/core/`**: violates invariant 6; `sale.order` in `Fixtures` is a test fixture only.
4. **Bypassing `Env` to write `Store` directly or skipping the undo log for performance**: violates invariants 4, 6, and 9; indexes and query pushdown must remain consistent within the `Env` transaction boundary.
5. **Adding implicit permission filtering to `Env` outside `AclService` and invariant 22**: would invalidate the semantic baseline of the existing 657 Java / 96 JS test cases and make it hard to prove that no bypass path exists.

---

## 9. Staged Rollout and Gates

| Stage | Content | Exit Criteria |
| :--- | :--- | :--- |
| Stage A (P0, closed) | R13, R2, R1 | `Env.bootstrap` store-call count and JdbcStore per-RPC latency materially reduced in `docs/BENCHMARK.md`; 8/8 benchmark operations ≥10x in the tuned profile; read/write path magnitudes reduced; full `./run-tests.sh` PASS plus concurrency, backfill, precomputation-consistency and immutable-row cases |
| Stage B (P1, closed + open) | R3, R12, R14, R15, R16, R17, R22, R23, R24, R26, R30 (closed), R4, R25 (partially addressed); **none open** | Domain-evaluation and SQL-pushdown equivalence comparisons pass, including `SqlInjectionBddTest` and `PerformanceRegressionTest.jdbcAndMemoryDomainEquivalence`; deterministic store-call regressions pass in `PerformanceRegressionTest.storeCallBounds`; new P1 items each start with `.feature` scenarios plus TDD cases and full `./run-tests.sh` PASS; auth/session and realtime bus stay disabled by default and benchmark docs are updated for auth overhead |
| Stage C (P2, closed + open) | R10, R5 (partially addressed); R7, R8, R9, R11, R18, R19, R20, R27, R28, R29, R32 (closed); **R21, R31 (open)** | Each item starts with a `.feature` specification and invariant where needed, then follows the TDD red→green→refactor loop; package migration has 0 cycles and passes full regression; multi-db and `dbfilter` keep single-db startup unchanged; the agent runtime stays disabled by default and never makes network calls in tests |
| Stage D (P3, closed) | R12 (closed) | `docs/README.md` §3 stays empty and §2 registers the complete mechanism document set; repeatable performance-regression cases and `docs/BENCHMARK.md` remain current |

**Unified gates** (following `AGENTS.md` §4.1):

1. New behavior is first written as scenarios in `features/*.feature` (normal path + boundary + failure/rollback; changes involving generations, modules, or meta-model must assert that `generation` is unchanged and data is uncorrupted after failure).
2. Implement as Java test cases through the TDD red→green→refactor loop and register in `TestSuite.CLASSES`; `./run-tests.sh` must pass completely.
3. Commit messages use English Conventional Commits (`type: Description`); behavior specifications, test cases, and implementation ship in the same unit commit.
4. Documents record only implemented mechanisms and verified results; recommendations in this roadmap must never be written as verified capabilities.

---

## 10. Evidence Index

| Topic | Source |
| :--- | :--- |
| Invariants and semantic boundaries | `AGENTS.md` §3 (28 items), §5 (known semantic boundaries), §6.1 (target package structure) |
| Performance measurements and hotspot attribution | `docs/ARCHITECTURE.md` §3 (complexity, microbenchmarks, hotspots, optimization route) |
| Live-server Odoo 19 comparison, `Env.bootstrap` JDBC bottleneck and R13 fix | `docs/BENCHMARK.md` §2–§4, `scripts/bench_vs_odoo.py`, `src/jodoo/core/meta/BootstrapLedger.java`, `src/jodoo/core/store/Store.java`, `src/jodoo/core/store/JdbcStore.java`, `features/rpc.feature` |
| Precomputed write-time tables (R2) | `src/jodoo/core/meta/Registry.java` `buildWriteTimeTables`, `src/jodoo/core/orm/Env.java` `validateRequired`/`unlinkCascade`, `test/jodoo/core/test/EvolutionTest.java`, `test/jodoo/core/orm/OrmTest.java` |
| Read/write/query hotspot sources, immutable COW rows (R1), equality field indexes (R3) and JDBC JSONB candidate lookup (R4) | `src/jodoo/core/store/Store.java`, `src/jodoo/core/store/MemoryStore.java`, `src/jodoo/core/store/JdbcStore.java`, `src/jodoo/core/orm/Env.java`, `src/jodoo/core/orm/Query.java`, `src/jodoo/core/expr/Domain.java`, `test/jodoo/core/test/StoreCrudTest.java`, `test/jodoo/core/test/ExprDomainTest.java`, `test/jodoo/core/runtime/ConnectionPoolTest.java` |
| Generations, declaration accumulation and cross-model triggers | `src/jodoo/core/meta/Registry.java`, `src/jodoo/core/meta/RegistryManager.java`, `test/jodoo/core/test/ComputeDependencyTest.java` |
| Transactions, connection pooling, `Store.Tx` JDBC coordination (R10) and SQL injection boundary | `src/jodoo/core/store/Store.java`, `src/jodoo/core/orm/Env.java`, `src/jodoo/core/store/JdbcStore.java`, `src/jodoo/core/store/ConnectionPool.java`, `src/jodoo/core/store/PooledConnection.java`, `src/jodoo/core/store/PoolConfig.java`, `features/orm.feature`, `features/sql_injection.feature`, `test/jodoo/core/runtime/ConnectionPoolTest.java`, `test/jodoo/core/bdd/SqlInjectionBddTest.java` |
| Modules and catalog synchronization | `src/jodoo/core/module/ModuleManager.java`, `src/jodoo/core/ir/IrModuleService.java` |
| Three-layer access control | `AGENTS.md` §3 invariant 22, `src/jodoo/core/ir/AclService.java`, `features/access_control.feature`, `test/jodoo/core/bdd/AccessControlBddTest.java`, `test/jodoo/core/ir/AclServiceTest.java` |
| Webclient, OWCS identity surfaces and security hardening | `addons/web/`, `src/jodoo/core/web/`, `features/webclient.feature`, `test/jodoo/core/bdd/WebClientBddTest.java`, `test/js/` |
| Deterministic store-call bounds and JDBC/MemoryStore domain equivalence (R12) | `test/jodoo/core/perf/PerformanceRegressionTest.java`, `test/jodoo/core/test/TestSuite.java` |
| Decimal precision and rounded numeric/monetary fields (R14) | `src/jodoo/core/meta/FieldType.java`, `FieldDef.java`, `src/jodoo/core/expr/Values.java`, `src/jodoo/core/orm/PrecisionService.java`, `src/jodoo/core/res/DecimalPrecisionDefs.java`, `features/orm.feature`, `features/rpc.feature`, `test/jodoo/core/bdd/DecimalPrecisionBddTest.java`, `test/jodoo/core/bdd/RpcBddTest.java` |
| Odoo-style SQL cursor (R15) | `src/jodoo/core/store/Cursor.java`, `Store.java`, `JdbcStore.java`, `src/jodoo/core/meta/CallContext.java`, `src/jodoo/core/orm/Env.java`, `test/jodoo/core/runtime/FakeJdbc.java`, `DbCursorTest.java`, `features/orm.feature`, `features/sql_injection.feature` |
| Test-only connection pool and TestCursor (R16) | `test/jodoo/core/runtime/TestPool.java`, `TestCursor.java`, `TestCursorTest.java`, `FakeJdbc.java`, `features/orm.feature` |
| TransientModel declaration and vacuum (R17) | `src/jodoo/core/meta/ModelDef.java`, `Model.java`, `Registry.java`, `MetaModelCodec.java`, `ModelIntrospector.java`, `src/jodoo/core/orm/Env.java`, `src/jodoo/core/ir/AclService.java`, `features/orm.feature`, `test/jodoo/core/bdd/TransientModelBddTest.java` |
| Current baseline for R18–R32 (multi-company, multi-database, `dbfilter`, agent runtime, auth/session, archiving, onchange/naming RPCs, `read_group`/`child_of`, chatter, `ir.sequence`, i18n, import/automation, realtime bus, completeness gaps, flex fields / `property.definition` / JSON `properties`) | `src/jodoo/core/meta/Call.java`, `src/jodoo/core/config/ServerConfig.java`, `src/jodoo/core/config/JodooConfig.java`, `src/jodoo/core/store/ConnectionPool.java`, `src/jodoo/core/orm/Env.java`, `src/jodoo/core/expr/Domain.java`, `src/jodoo/core/orm/Query.java`, `src/jodoo/core/ir/AclService.java`, `src/jodoo/core/ir/IrDefs.java`, `src/jodoo/core/ir/ServerActionService.java`, `src/jodoo/core/http/RpcServer.java`, `src/jodoo/core/res/CompanyService.java`, `src/jodoo/core/res/ResDefs.java`, `src/jodoo/core/web/WebApp.java`, `host/JodooServerMain.java`, `test/jodoo/core/runtime/FakeJdbc.java`, `features/sql_injection.feature`, `AGENTS.md` §5 |
| Verification entry point | `./run-tests.sh`, `features/*.feature`, `test/jodoo/core/bdd/*BddTest.java` |
