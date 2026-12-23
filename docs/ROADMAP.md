# jodoo Evolution Recommendations and Priority Route

> This is an **internal recommendations document** for jodoo, based on the current implementation in `src/jodoo/core/`, the 22 core invariants in `AGENTS.md` §3 and known semantic boundaries in §5, and the performance measurements in `docs/ARCHITECTURE.md` §3. It proposes prioritized improvements with acceptance criteria.
>
> **Positioning statement**: everything listed here is a **recommendation, not an implemented or verified capability**. Each item states its evidence source, expected benefit, constraints, and acceptance method. Once implemented, update the corresponding `features/*.feature` and Java test cases first, then register the corresponding mechanism document in `docs/README.md` §2. This document does not record HEAD commit hashes; source state is described only as "consistent with the current implementation" plus file paths/line numbers.
>
> **Path convention**: all source, specification, and script paths are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`).

## 0. Evaluation Baseline

Current baseline: **462 PASS / 0 FAIL**, 81 production classes, 22 `.feature` specifications, 51 registered test classes; implemented mechanisms cover declaration composition, inheritance and method-layer chains, ORM, meta-model, xmlid, module lifecycle, IR (`ir.ui.view`, `ir.ui.menu`, `ir.actions*`, `ir.attachment`), Odoo base `res.*`, bounded HTTP server, durable multi-instance cron worker pool, explicit HTTP/cron worker roles, lock-free `MemoryStore`, properties-based startup configuration, the `./run-server.sh` host entry point, and cross-VM registry generation synchronization over a shared `Store` with optional PostgreSQL `LISTEN/NOTIFY` wakeup.

Recommendations are prioritized along three dimensions rather than by feature count:

1. **Invariant compatibility**: must not violate the 22 core invariants in `AGENTS.md` §3 (especially invariant 1, no model class generation; invariant 5, zero third-party dependencies; invariant 11, meta-model isomorphism with "Java method layers are not serialized into the meta-model"; and invariant 6, business modules externalized).
2. **Evidence strength**: prioritize deterministic issues backed by measurements (`docs/ARCHITECTURE.md` §3.2) or explicitly recorded in `AGENTS.md` §5; avoid unsupported performance or security claims.
3. **Benefit / risk ratio**: eliminate architecture-independent naive implementation bottlenecks first, then close semantic loops, then tidy engineering structure.

---

## 1. Recommendations at a Glance

| ID | Recommendation | Category | Priority | Primary Evidence | Disruptiveness |
| :--- | :--- | :--- | :--- | :--- | :--- |
| R1 | Make `Store` rows immutable / copy-on-write and remove full-row copies on reads (global lock removed in `MemoryStore`; defensive full-row copy on `get` remains) | Performance | P0 | `ARCHITECTURE.md` §3.2–3.3 | Low (interface unchanged) |
| R2 | Precompute required-field sets, proxy edges, and incoming-reference tables into `Registry` | Performance | P0 | `Env.java:486-494,511-522,313-339` | Low |
| R3 | Add lightweight `(model, field)` indexes to replace full-table `search` scans | Performance | P1 | `Env.java:347-352`; measured 18.6 µs/row | Medium |
| R4 | Push domain / `rank` / `order` down to SQL in `JdbcStore` | Performance | P1 | `JdbcStore.java:46-49` | Medium |
| R5 | Merge incremental declarations for the same model in `dynamicDefs`, or implement incremental `compose` | Performance | P2 | `RegistryManager.java:93-102`; measured 425 µs/generation | Medium |
| R6 | Complete cross-model dot-path dependency triggering | Semantics | P1 | `AGENTS.md` §5 item 3 | Low |
| R7 | Synchronize inverse sides of `MANY2MANY` relations | Semantics | P2 | `AGENTS.md` §5 item 7 | Medium |
| R8 | Apply `ondelete` cascading cleanup of user data on module uninstall | Semantics | P2 | `AGENTS.md` §5 item 8 | Medium |
| R9 | Define the insertion point and boundaries for ACL / record rules | Semantics | P2 | `AGENTS.md` §5 item 6 | High (requires a new invariant) |
| R10 | Define cooperative semantics between `Env` and JDBC transactions | Semantics | P2 | `AGENTS.md` §5 item 5 | High |
| R11 | Complete the target package migration in `AGENTS.md` §6.1 and remove transitional bidirectional coupling | Engineering | P2 | `AGENTS.md` §6.1 | Medium |
| R12 | Establish a repeatable performance regression baseline and complete the mechanism document set | Engineering | P3 | `docs/README.md` §3 | Low |

---

## 2. Performance Recommendations (P0–P2)

The architecture itself is not the bottleneck: a 1-layer method call takes **44 ns**, a 21-layer super chain **260 ns**, and full `compose` on generation change **425 µs**; meanwhile `env.read` takes **232 ns/call**, entirely from `MemoryStore.get`'s full-row copy, and `env.create` **159 µs/row** and `env.search` **18.6 µs/row** (synthetic model with 211 fields / 5,000 rows, JDK 17.0.4.1, single thread, one-off microbenchmark; see `docs/ARCHITECTURE.md` §3.2). All recommendations below therefore **leave the "metadata + ordered function-layer chains + generation-immutable `Registry`" architecture unchanged**.

### R1 Immutable / Copy-on-Write Rows (P0)

- **Problem (partially addressed)**: `MemoryStore` now uses per-model `ConcurrentHashMap` tables with copy-on-write rows and no global lock (`MemoryStore.java:19-55`), removing the store-level concurrency ceiling; `get` still copies the entire row with `new LinkedHashMap<>(rec)` so `Env` can stage and undo edits, so reading one field of a 211-column row still copies 211 entries. Remaining work is a structural row representation that avoids the full copy while preserving `Env` undo semantics.
- **Recommendation**: store rows as immutable maps; return a read-only view or direct read-only access on the read path, generate a new row via copy-on-write on `write`, and replace it by `(model, id)`; converge the global lock into striped locks or per-row CAS on `ConcurrentHashMap`, keeping the `Store` interface and `Env` undo semantics unchanged.
- **Constraints**: callers holding an old row must never observe in-place mutation after a generation switch or concurrent write; "fail and roll back" in `AGENTS.md` §3 invariant 4 must continue to hold.
- **Acceptance**: existing `StoreCrudTest`, `OrmTest`, `EvolutionTest` all pass; add cases for "read path does not copy the entire row" and "concurrent read/write isolation"; microbenchmark at the same scale shows `env.read` materially below 232 ns.

### R2 Precomputed Write-Time Tables (P0)

- **Problem**: `validateRequired` traverses every field of the model (`Env.java:486-494`); `queueTriggers` executes `store.ids(pe.child())` as a full-table scan for each `_inherits` proxy edge (`Env.java:511-522`); `flush` selects the minimum-rank key from `todo` on each round (`Env.java:555-593`); `unlinkCascade` scans all models × fields for incoming references (`Env.java:313-339`).
- **Recommendation**: add tables during `Registry.compose` — `requiredFieldsByModel`, `proxyChildrenByParent` (turning child-table full scans into reverse lookups keyed by `(delegate, m2o)`), `incomingReferencesByModel`, and `orderedRanks`; `Env` queries these tables directly instead of re-deriving them on every write.
- **Constraints**: precomputed tables must be published immutably with their generation, consistent with `AGENTS.md` §3 invariants 2 and 3; a modest increase in `compose` cost (O(declarations)) is acceptable to reduce hot-path cost.
- **Acceptance**: `ComputeConstraintTest`, `InheritanceTest`, `OrmTest` ondelete and compute-propagation cases all pass; add a case verifying that precomputed tables take effect in the new generation after dynamically adding fields or delegation.

### R3 Lightweight Field Indexes (P1)

- **Problem**: `Env.search` fetches `store.ids(model)` and evaluates `Query.match` row by row (`Env.java:347-352`), rebuilding `effectiveDomain` and recursively parsing prefix domains for each row (`Query.java:55-57`, `Domain.java:13-58`).
- **Recommendation**: maintain inverted/sorted indexes keyed by `(model, field)` at the `Registry` or `Store` layer covering equality, comparison, and `active` filtering; hoist `effectiveDomain` normalization out of the loop; perform index updates within the same `Env` undo log as row writes so failures roll back.
- **Constraints**: indexes must not define their own transaction boundaries outside `Env` (`AGENTS.md` §3 invariant 9); `MemoryStore` and `JdbcStore` must remain semantically equivalent.
- **Acceptance**: `ExprDomainTest`, `OrmTest`, `RpcBddTest` all pass; add equivalence tests showing that complex domains (prefix `& | !`, dot paths, like) produce identical results with and without indexes.

### R4 JDBC Query Pushdown (P1)

- **Problem**: `JdbcStore` stores `(model, id, data)` in a generic table and executes per-row `SELECT data ...` (`JdbcStore.java:46-49`), so `search` can only fetch all primary keys and deserialize row by row.
- **Recommendation**: generate SQL `WHERE`/`ORDER BY` for safely pushable domain leaves and `order` clauses (via JSON extraction or column projection), keeping in-`Env` `Expr` evaluation as a fallback path; for cross-process concurrency, add database-level upsert/sequence support to replace the current same-JVM `synchronized` approach.
- **Constraints**: no per-model DDL (`AGENTS.md` §3 invariant 1); pushed-down results must match `Query.match` row-by-row evaluation exactly, especially `active_test`, `=?`, dot-path any-match, and null semantics.
- **Acceptance**: `ConnectionPoolTest` and `FakeJdbc` integration cases all pass; add an equivalence test comparing pushdown against in-memory evaluation.

### R5 Declaration Merging and Incremental Composition (P2)

- **Problem**: `RegistryManager.publish` appends each new `ModelDef` to `dynamicDefs` and recomposes in full (`RegistryManager.java:93-102`); `compose` time grows approximately linearly with the number of online changes, and old-generation metadata survives as long as in-flight `Env` instances hold it.
- **Recommendation**: normalize and merge incremental declarations for the same `(module, name)` (field and method layers still preserve append semantics, see `ARCHITECTURE.md` §2.2), or implement incremental `compose` restricted to affected models; establish an observable lifetime boundary for old-generation metadata.
- **Constraints**: `AGENTS.md` §3 invariant 2 (generation isolation) and invariant 11 (`sync`/`reload` idempotence) must not degrade; method layers must never be silently deleted or reordered.
- **Acceptance**: `EvolutionTest`, `MetaModelTest`, `MetaRpcTest` all pass; add a regression assertion that `compose` time does not grow linearly with the number N of consecutive dynamic publishes.

---

## 3. Semantic Gap Recommendations (P1–P2)

All gaps below are explicitly documented in `AGENTS.md` §5. The recommended sequence is "close the boundaries of already-declared contracts first, then introduce new security/transaction semantics".

### R6 Cross-Model Dot-Path Dependency Triggering (P1)

- **Current state**: parent field changes do not yet trigger child model computations; current triggers cover same-model root relation changes, o2m reverse propagation, and `_inherits` proxy-field related propagation (`AGENTS.md` §5 item 3).
- **Recommendation**: parse `x.y.z` cross-model dependency edges in `Registry.buildTriggersAndRank`, propagate along `m2o`/`o2m` relations to associated records' computed fields on write, and settle via rank topology; detect newly introduced dependency cycles.
- **Acceptance**: add scenarios to `features/` and Java cases covering "modifying a parent model field converges child model related/compute fields after `flush`" and cyclic dependency rejection; `ComputeConstraintTest` all pass.

### R7 Symmetric `MANY2MANY` Inverse Synchronization (P2)

- **Current state**: `MANY2MANY` is stored as an in-row id list and does not automatically maintain an inverse field (`AGENTS.md` §5 item 7).
- **Recommendation**: specify `relation` / `column1` / `column2` / `inverse` semantics on `FieldDef`, or introduce a relation table maintained symmetrically on both sides by `Env` together with `ondelete`; decide at the same time whether `m2m` fields remain directly readable from `Store` rows.
- **Trade-off**: a relation table is closer to Odoo and easier to index, but changes the "DDL-free generic per-row map" storage convention; in-row symmetric synchronization is a smaller change but cannot support large-scale relation queries. Define the boundary before implementing.
- **Acceptance**: add scenarios to `features/orm.feature` covering additions/deletions on both sides, `unlink` with `SET_NULL`/`CASCADE`, idempotence, and transaction rollback.

### R8 Module Uninstall Data Cleanup Semantics (P2)

- **Current state**: module uninstall deletes only records created by its `data`, not user-created records of that module's models, and does not propagate `ondelete` (`AGENTS.md` §5 item 8).
- **Recommendation**: decide and document the trade-off — to approach Odoo, `ModuleManager.uninstall` should atomically perform "model record cleanup → `ondelete` propagation → declaration uninstall → `ir.model*` projection" within a single `Registry` generation, preserving reverse-dependency protection and whole-operation rollback on failure (`AGENTS.md` §3 invariant 10).
- **Constraints**: a failed uninstall must leave no partially cleaned data or changed `generation`; `ir.module*` catalog state must be asserted consistent.
- **Acceptance**: extend `features/modules.feature` and `ModulesBddTest` to cover uninstalls with user data and relation references, both successful and rolled back mid-way.

### R9 ACL and Record Rules Boundary Design (P2, Requires a New Invariant)

- **Current state**: no ACL / record rules (`AGENTS.md` §5 item 6).
- **Recommendation**: define the design boundary before implementation — declaration and combination rules for `ir.model.access` / `ir.rule`, integration with `res.groups` transitive closure (`GroupService`), `sudo`/`with_user` context, and a unified interception point across `Env.search`/`read`/`create`/`write`/`unlink`. Because permission semantics are involved, add a 16th core invariant and corresponding `.feature` specification first; do not silently bolt filtering onto the existing `Env`.
- **Risk**: permission semantic errors have higher consequence than performance issues; do not ship until the specification and test matrix (allow, deny, combined rule domains, group inheritance, bypass paths) are complete.
- **Acceptance**: add `features/access_rights.feature` + `AccessRightsBddTest` covering normal, boundary, denial, and rollback paths, and verify no read/write entry point bypasses `Env`.

### R10 Coordination Between `Env` Undo Log and JDBC Transactions (P2)

- **Current state**: the `Env` undo log is the transaction boundary rather than a database transaction; `JdbcStore` guarantees atomicity within one JVM via `synchronized`, while cross-process concurrency requires database-level upsert/sequence (`AGENTS.md` §5 item 5).
- **Recommendation**: define a consistency protocol between the two layers — inside `Env.inTransaction`, borrow a single connection and bind `create/write/unlink` to that connection's database transaction; on exception, roll back the database first and then run the undo log in reverse; eliminate cross-process write conflicts with database sequences and unique constraints.
- **Constraints**: `AGENTS.md` §3 invariants 4 and 9 must both hold; connection borrow/return semantics and fatal SQLState recycling must not break the transaction boundary.
- **Acceptance**: extend `ConnectionPoolTest` and explicit-transaction cases in `OrmTest` to "two concurrent sessions writing + exception rollback" and "connection invalidation recovery".

---

## 4. Engineering Recommendations (P2–P3)

### R11 Target Package Migration and Coupling Removal (P2)

- **Current state**: the root-package classes `Expr/Domain/Values/Registry/Call/RpcServer` have not been migrated and have transitional bidirectional references with `orm`; `Env.flush` calling `Expr.parse` directly and `MetaModel` calling `orm.Env` directly are legacy couplings from stages 0/4 (`AGENTS.md` §6.1).
- **Recommendation**: migrate incrementally in the order `meta → orm → expr → runtime → http`, removing one reverse import at a time via SPI or unidirectional interfaces, and run a full regression after each migration; retain the admission rules "no mutable global state", "mirrored test packages", and "one `*Test.java` per subsystem".
- **Acceptance**: after each migration, `./run-tests.sh` passes and no reverse cross-package imports remain; update `AGENTS.md` §2 and §6.1 class maps.

### R12 Repeatable Performance Baseline and Complete Mechanism Document Set (P3)

- **Current state**: the microbenchmarks in `docs/ARCHITECTURE.md` §3.2 were one-off temporary code and are not in the repository; `docs/README.md` §3 still lists four mechanism documents to be written: `ORM-SEMANTICS.md`, `META-MODEL.md`, `MODULE-LIFECYCLE.md`, `IR-AND-RES.md`.
- **Recommendation**:
  1. Add zero-dependency, repeatable performance-regression cases under `test/` (fixed model size and iteration count, recording only magnitudes and relative changes, never writing `src/`, `main`, or production baseline commitments) to validate the gains from R1–R5;
  2. Write the four mechanism documents in the dependency order of `docs/README.md` §3, grounding each in actual paths/line numbers under `src/jodoo/core/` and the corresponding `features/*.feature` and `*BddTest`;
  3. Register each completed document in `docs/README.md` §2 and remove it from §3.
- **Acceptance**: `./run-tests.sh` passes; documents contain no conflicts with `AGENTS.md` §3 invariants or §5 boundaries.

---

## 5. Directions Explicitly Not Recommended

The following directions conflict with the project's positioning or existing invariants and **are not evolution options**:

1. **Generating model Java classes, introducing bytecode enhancement, or embedding a Python interpreter**: violates `AGENTS.md` §3 invariants 1 and 5; method-layer chains are measured at tens of nanoseconds, which is not a reason to replace the architecture.
2. **Serializing Java method bodies into the `ir.model*` meta-model**: violates invariant 11; compute rules should continue through the `Expr` DSL, and business methods are injected as in-process `Method` functions.
3. **Writing business models such as sales/purchase/inventory into `src/jodoo/core/`**: violates invariant 6; `sale.order` in `Fixtures` is a test fixture only.
4. **Bypassing `Env` to write `Store` directly or skipping the undo log for performance**: violates invariants 4, 6, and 9; indexes and query pushdown must remain consistent within the `Env` transaction boundary.
5. **Adding implicit permission filtering to `Env` before defining security invariants**: would invalidate the semantic baseline of the existing 300 test cases and make it hard to prove that no bypass path exists.

---

## 6. Staged Rollout and Gates

| Stage | Content | Exit Criteria |
| :--- | :--- | :--- |
| Stage A (P0) | R1, R2 | Read/write path magnitudes reduced; all existing 386 cases pass plus new concurrency and precomputation-consistency cases |
| Stage B (P1) | R3, R4, R6, R12 (performance baseline part) | Domain-evaluation equivalence comparisons pass; cross-model dependency triggering scenarios included in `features/` and verified |
| Stage C (P2) | R5, R7, R8, R9, R10, R11 | Each item starts with a `.feature` specification and invariant (e.g., R9), then follows the TDD red→green→refactor loop; package migration has no cycles and passes full regression |
| Stage D (P3) | R12 (mechanism document set part) | `docs/README.md` §3 stays empty and §2 registers the complete mechanism document set (including `docs/CONCURRENCY-AND-SCALING.md`); repeatable performance-regression cases remain |

**Unified gates** (following `AGENTS.md` §4.1):

1. New behavior is first written as scenarios in `features/*.feature` (normal path + boundary + failure/rollback; changes involving generations, modules, or meta-model must assert that `generation` is unchanged and data is uncorrupted after failure).
2. Implement as Java test cases through the TDD red→green→refactor loop and register in `TestSuite.CLASSES`; `./run-tests.sh` must pass completely.
3. Commit messages use English Conventional Commits (`type: Description`); behavior specifications, test cases, and implementation ship in the same unit commit.
4. Documents record only implemented mechanisms and verified results; recommendations in this roadmap must never be written as verified capabilities.

---

## 7. Evidence Index

| Topic | Source |
| :--- | :--- |
| Invariants and semantic boundaries | `AGENTS.md` §3 (15 items), §5 (known semantic boundaries), §6.1 (target package structure) |
| Performance measurements and hotspot attribution | `docs/ARCHITECTURE.md` §3 (complexity, microbenchmarks, hotspots, optimization route) |
| Read/write/query hotspot sources | `src/jodoo/core/MemoryStore.java`, `src/jodoo/core/runtime/JdbcStore.java`, `src/jodoo/core/orm/Env.java`, `src/jodoo/core/orm/Query.java`, `src/jodoo/core/Domain.java` |
| Generations and declaration accumulation | `src/jodoo/core/Registry.java`, `src/jodoo/core/RegistryManager.java` |
| Transactions and connection pooling | `src/jodoo/core/orm/Env.java`, `src/jodoo/core/runtime/ConnectionPool.java` |
| Modules and catalog synchronization | `src/jodoo/core/module/ModuleManager.java`, `src/jodoo/core/ir/IrModuleService.java` |
| Verification entry point | `./run-tests.sh`, `features/*.feature`, `test/jodoo/core/bdd/*BddTest.java` |
