# jodoo ORM Semantics

> This is an **internal technical document** of jodoo explaining the execution semantics of `Env`: undo-log transactions, `Expr`/`Domain` evaluation, rank-ordered computed-field settlement, constraint checks, `ondelete` propagation, and `_inherits` proxy reads/writes. All descriptions correspond to the current implementation in `src/jodoo/core/` and are consistent with `AGENTS.md` §3 core invariants and §5 known semantic boundaries.
>
> **Path convention**: all source, specification, and script paths are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`).

## 0. Scope and Internal State

`Env` (`src/jodoo/core/orm/Env.java:27-35`) is pinned to one `Registry` generation (`reg`), one `Store` (`store`), and a numeric user id (`uid`). It holds five pieces of per-environment state:

| Field | Type | Role |
| :--- | :--- | :--- |
| `todo` | `Map<Registry.FieldKey, Set<Integer>>` | Stored computed fields pending settlement, keyed by `(model, field)` |
| `checks` | `Map<String, Set<Integer>>` | Fields pending constraint invocation, keyed by `"model.field"` |
| `compiled` | `Map<Registry.FieldKey, Expr.Node>` | Per-`Env` cache of parsed compute expression ASTs (`Env.java:34`) |
| `undo` | `List<Runnable>` | Inverse operations replayed in reverse on rollback |
| `tx` | `Store.Tx` | Optional store-level transaction bound to the outermost `Env` transaction (`Store.java`) |
| `txDepth` | `int` | Nesting counter for `begin()`/`commit()`/`abort()` |

`Registry` supplies the immutable precomputed tables consumed by `Env`: `rank`, `triggers`, `reverseTriggers`, and `proxyEdges` (`src/jodoo/core/Registry.java:32-35,389-400`). Abstract models (mixins) are rejected by `requireConcrete` before any record operation (`Env.java:451-457`).

---

## 1. Transactions and Undo Log

### 1.1 Inverse Operations

Every `Store` mutation is recorded before it is applied:

- `put(model, id, row)` captures the previous row via `store.get` and appends an undo action that either deletes the row (if it did not exist) or restores the previous row (`Env.java:37-44`).
- `delete(model, id)` captures the previous row and appends an undo action that restores it (`Env.java:46-52`).

`rollback()` first closes (rolls back) an active `Store.Tx` if the store supplied one, then executes `undo` in reverse order, and finally clears `undo`, `todo`, `checks` and the batch row cache. The undo log remains the authoritative compensation mechanism (invariant 4); for JDBC stores, the database transaction makes abort atomic with it.

### 1.2 Nesting and Atomic Boundaries

`begin()` clears `undo` and calls `store.openTransaction()` only when `txDepth` transitions from 0 to 1; `commit()` commits the store transaction and clears `undo` when returning to 0; `abort()` triggers `rollback()` when returning to 0 (and guards against negative depth when a commit itself fails). `JdbcStore` pins one non-auto-commit pooled connection per active thread transaction via a `ThreadLocal`, hands statement operations a non-closing view of that connection, commits once at the outermost depth, and on close rolls back, restores `autoCommit=true` and returns the connection to the pool. `ConnectionPool.release` also restores `autoCommit` defensively and statement-level fatal SQLState errors mark the borrowed connection broken for eviction. `MemoryStore` and other stores returning `null` from `openTransaction()` continue to rely on the undo log alone. Because `create`, `write`, and `unlink` each call `begin()` at entry and wrap their body in `try { ... commit(); } catch (Exception e) { abort(); throw e; }`, nested calls (such as `_inherits` parent creation or `ondelete` cascades) share the outer transaction and failures roll back the entire unit (`Env.java:173-214,216-262,278-286`).

`inTransaction(TxWork<T>)` exposes the same boundary explicitly for compound operations (`Env.java:264-275`). Note that `unlink` catches `RuntimeException` specifically (`Env.java:285`), whereas `create`/`write`/`inTransaction` catch `Exception`.

### 1.3 Generation Bootstrap

`Env.bootstrap(reg, store)` runs after a registry generation change (`src/jodoo/core/orm/Env.java`). For each concrete model with existing rows, it:

1. Loads rows in one batch via `Store.getAll(model, ids)` and backfills missing keys with `Values.coerce(f, f.defaultValue)` for every non-proxy field that has a default (idempotent: only when `!row.containsKey(f.name)`), recording undo snapshots before each write;
2. Enqueues all ids for stored computed fields (`f.compute != null && f.store`) into `todo`;
3. Calls `flush()` and `commit()` inside a single `begin()` transaction.

HTTP entry points pass `RegistryManager.bootstrapLedger()` (`src/jodoo/core/BootstrapLedger.java`) to `Env.bootstrap`. The ledger records settled `(Registry, Store)` pairs instance-scoped to the manager, so a generation's defaults/computes are settled once per store locally and every new generation re-settles; direct `Env.bootstrap` calls without a ledger always settle. Query paths (`search`, `searchCount`, `searchRead`, `readGroup`, batched `read`, `write`, `unlinkCascade`) use operation-scoped `Store.getAll` prefetch cleared on operation exit or rollback, so no stale row cache survives between operations.

An `Env` created directly against the new `Registry` without `bootstrap` still reads under the new generation view, where historical rows lack the new keys and return `null` (`AGENTS.md` §5).

---

## 2. Write Path and Validation

### 2.1 `create`

`Env.create(model, vals)` (`Env.java:173-214`):

1. `requireConcrete(model)` and `begin()`;
2. `splitDelegated(model, vals)` separates local fields from `_inherits` proxy fields (§7);
3. For each delegate, resolves the m2o link from `local` or the link field's default; if no parent id is present, recursively creates the parent record with delegated values; if exactly one parent id is present, calls `write` on the parent; more than one raises `"ambiguous delegation link"` (`Env.java:179-191`);
4. Allocates `id = store.nextId(model)`, fills defaults for non-proxy fields, and applies validated local values, skipping `readonly && compute != null` fields (`Env.java:192-203`);
5. `validateRequired(model, row)` checks all non-proxy `required` fields with no `compute` (`Env.java:486-494`);
6. `put`, `queueTriggers` with `row.keySet() ∪ split.proxyFields`, `flush`, `commit`.

### 2.2 `write`

`Env.write(model, ids, vals)` (`Env.java:216-262`) converts `ids` to an immutable `List`, splits delegated values, and writes only fields whose value actually changed (`!Objects.equals(row.get(f.name), v)`) so unchanged fields do not trigger computes. Delegated values are passed through to the parent record, auto-creating it when the link is missing. After `validateRequired` on each target row, it calls `queueTriggers(model, changed, target)` and `flush()`; if `changed` is empty it commits and returns immediately.

### 2.3 `validate`

`validate(FieldDef f, Object value)` (`Env.java:465-484`) enforces four checks in order:

1. `Values.compatible(f.type, value)` rejects incompatible Java types (`Values.java:112-124`);
2. `Values.coerce(f, value)` normalizes the value (`Values.java:95-110`);
3. `SELECTION` values must belong to `f.selection`;
4. Relational fields (`isRelational()`) require every referenced id to exist in `store.get(f.comodel, id)`; `REFERENCE` fields are parsed via `Values.parseReference` (`"model,id"` or `[model, id]`) and must point to an existing, non-abstract model and record (`Values.java:70-93`).

---

## 3. Computed Fields and Rank Settlement

### 3.1 Precomputed Dependency Tables

`Registry.buildTriggersAndRank` (`Registry.java:269-347`) builds the settlement graph from concrete models only:

- For each computed field with `depends`, a `ComputedSpec(model, field, depends, rank)` is registered under `triggers[model + "." + root]` where `root` is the first path segment (`Registry.java:276-280`).
- If `root` is a relational field with `inverse`, a `ReverseTrigger` is registered under `reverseTriggers[comodel]`, so changes on child records can mark parent computed fields (`Registry.java:281-285`).
- For `_inherits` proxy fields, a rank edge `delegate.source → child.proxy` and a `ProxyEdge` are added so parent field changes propagate to child computes depending on the proxy (`Registry.java:290-310`).
- `addRankEdges` follows relational path segments (`Registry.java:349-361`), rejects self-dependent computes, and requires the first segment to exist on the model.
- Kahn topological sort assigns `rank` to every computed field and throws `"cyclic compute dependency detected"` if `visited != indeg.size()` (`Registry.java:311-330`). All `ComputedSpec` / `ReverseTrigger` / `ProxyEdge` entries are then stamped with their final `rank` (`Registry.java:331-346`).

### 3.2 Queueing Triggers

`queueTriggers(model, changed, ids)` (`Env.java:496-534`) performs three actions:

1. Every changed field is added to `checks` for constraint evaluation (`Env.java:498`).
2. For each `ComputedSpec` found via `reg.triggersFor(model, field)`, if a `depends` root matches the changed field, `resolveTargets` walks path segments via `Values.idsOf(read(...))` and enqueues affected ids into `todo` and `checks` (`Env.java:499-509,536-553`).
3. `reg.proxyEdgesFor(model, field)` scans child records via `store.ids(pe.child())` to find those whose link points at the changed parent ids, and enqueues the corresponding child computes (`Env.java:510-522`).
4. `reg.reverseTriggersFor(model)` reads `rt.inverseField()` on the changed records and enqueues parent computes (`Env.java:524-533`).

As documented in `AGENTS.md` §5, cross-model dot-path dependency **triggering** beyond the relations described above is not yet implemented: `resolveTargets` follows a path when computing targets for an already-registered trigger, but parent field changes do not automatically enqueue child computes for arbitrary `x.y.z` paths.

### 3.3 `flush` Convergence

`flush()` (`Env.java:555-593`) loops while `todo` or `checks` is non-empty, with `guard > 100000` raising `"flush did not converge"`:

- **Compute phase** (when `todo` is non-empty): selects the minimum `Registry.FieldKey` by `(rankOf(model, field), "model.field")` lexicographic order (`Env.java:561-567`). Non-stored computed fields are skipped because they are evaluated on read. The cached `Expr.Node` is evaluated for each id, coerced to the field type, and written with `put` only when the value differs from the existing row; any such write calls `queueTriggers` again, allowing cascades (`Env.java:568-579`).
- **Constraint phase** (when `todo` is empty): removes the next `checks` key, deduplicates via `processedConstraints` (`key + ":" + ids.hashCode()`), parses `"model.field"`, and invokes every `Constraint` whose `fields()` contains that field via `invoke(modelName, ids, c.method())` (`Env.java:580-591`).

Because computed fields are settled before checks, constraints always observe settled values. Constraint methods are ordinary method layers and therefore obey `Model.invoke` / `Call.invokeSuper` semantics (`docs/ARCHITECTURE.md` §2.3).

### 3.4 Non-Stored Computed Fields

`Env.read` (`Env.java:112-138`) evaluates non-stored computed fields on demand: it lazily parses `f.compute` into an `Expr.Node` in `Env.compiled`, evaluates it against `(this, model, id)`, and coerces the result via `Values.coerce(f, ...)` (`Env.java:123-127`). Stored computed fields are read from the row. If a raw o2m/m2m value is `null` and `f.inverse` is set, `read` performs a fallback scan over `store.ids(f.comodel)` to derive ids whose inverse contains `id` (`Env.java:129-136`).

---

## 4. Expression and Domain Evaluation

### 4.1 `Expr` DSL

`Expr.parse(String)` (`src/jodoo/core/Expr.java:20-26`) tokenizes strings, numbers, identifiers (including dot paths), and two-character operators, then compiles to a tree of `Expr.Node` lambdas (`Object eval(Env, String model, int id)`). Precedence from lowest to highest (`Expr.java:73-191`): `or`/`||` → `and`/`&&` → `not` → comparisons (`==`, `!=`, `>`, `>=`, `<`, `<=`, `=`) → `+`/`-` (string concatenation when either operand is a `String`) → `*`/`/` (division by zero yields `0.0`) → unary `-` → primary.

Built-in functions (`Expr.java:193-222`): `sum`, `count`, `len`, `abs`, `min`, `max`, and `if(cond, then, else)`. Identifiers resolve through `Values.path(env, model, id, name)`; `true`, `false`, and `null` are literals (`Expr.java:178-188`). Comparison semantics with null operands are defined in `DomainCmp.apply` (`Expr.java:231-251`).

### 4.2 `Domain` and `Values.path`

`Domain.match(env, model, id, tokens)` (`src/jodoo/core/Domain.java:14-17`) parses Odoo prefix notation: `&` (arity 2), `|` (arity 2), `!` (arity 1), and 3-element leaf `[field, op, value]` (`Domain.java:19-40`). Supported leaf operators (`Domain.java:42-61`): `=`/`==`, `!=`/`<>`, `>`, `>=`, `<`, `<=`, `in`, `not in`, `ilike`, `not ilike`, `like`, `not like`, `=?`, `=ilike`. `=?` and `=ilike` evaluate to `true` when the expected value is falsy (`Domain.java:57-58`), matching Odoo's optional-filter convention. `like`/`ilike` perform substring matching, or SQL-style `%` and `_` wildcard matching when present (`Domain.java:68-88`).

All leaf operators compare against the **list** of values returned by `Values.path(env, model, id, field)` (`Values.java:19-43`): relational hops expand to related ids, and every operator uses any-match (or none-match for negation) semantics. The `id` pseudo-field is supported as the first path segment (`Values.java:27-33`).

### 4.3 Query, RecordSet, and ReadGroup

`Query` (`src/jodoo/core/orm/Query.java:18-41`) is immutable; each `withX()` returns a new instance. `effectiveDomain` adds an implicit `["active", "=", true]` leaf when `activeTest` is unset (defaulting to whether the model has an `active` field) and the domain does not already mention `active` (`Query.java:43-53`). `select` sorts by `order` terms (dot paths supported, nulls last per Odoo SQL `NULLS LAST`, id ascending tie-break) and applies `offset`/`limit` (`Query.java:59-98,108-123`). `Env.search` iterates `store.ids(model)`, calls `q.match`, then `q.select` (`Env.java:347-353`); `searchCount`, `searchRead`, `nameGet`, `nameSearch`, and `readGroup` share the same evaluation core (`Env.java:355-429`).

`RecordSet` (`src/jodoo/core/orm/RecordSet.java:18-31`) is an immutable `(env, model, ids)` value with deduplicated ids and a concrete-model check; all transformations return new instances, while `write`/`unlink`/`create` delegate to `Env` (`RecordSet.java:52-160`). `ReadGroup` (`src/jodoo/core/orm/ReadGroup.java:25-71`) buckets matched ids by `groupBy` values, emits `__count` and `__domain`, evaluates `field:op` aggregates (`count`, `sum`, `avg`, `min`, `max`; default `sum`), and applies `order`/`offset`/`limit` to the resulting group rows (`ReadGroup.java:16-22,99-124`).

---

## 5. `ondelete` Propagation

`Env.unlink` (`Env.java:278-286`) calls `unlinkCascade(model, id, visited)` for each id inside one transaction, using `visited` (`"model#id"`) to prevent reprocessing (`Env.java:288-341`). Two ordered passes precede `delete(model, id)`:

1. **Own o2m fields take precedence** (`Env.java:291-311`): for each `ONE2MANY` field with `inverse` whose `comodel` is concrete and has the inverse field, action defaults to `OnDelete.CASCADE` (`Env.java:297`). Matching child rows are processed by `RESTRICT` (throws), `CASCADE` (recursive `unlinkCascade`), or `SET_NULL` (sets the inverse to `null`). Doing this first ensures Odoo cascade semantics win over the child's m2o `SET_NULL`.
2. **Incoming m2o/m2m references** (`Env.java:312-339`): scans every concrete model and field whose `comodel` equals the deleted model, with action defaulting to `OnDelete.SET_NULL` (`Env.java:318`). `RESTRICT` throws, `CASCADE` recurses on the referencing record, and `SET_NULL` clears the m2o value or removes the id from the m2m list.

`OnDelete` (`src/jodoo/core/orm/OnDelete.java:6-21`) defines `RESTRICT`, `SET_NULL`, and `CASCADE`, with `defaultFor` returning `CASCADE` for `ONE2MANY` and `SET_NULL` for `MANY2ONE`/`MANY2MANY`. Any thrown `RESTRICT` exception triggers `abort()` and restores the entire undo log (`AGENTS.md` §3 invariant 8). Foreign keys in the database are not used; deletion propagation is performed in `Env` (`AGENTS.md` §5).

---

## 6. `_inherits` Proxy Reads and Writes

`Registry.expandDelegation` (`Registry.java:229-267`) detects delegation cycles, validates that each delegate is concrete and linked by a local `MANY2ONE` whose `comodel` matches the delegate, and copies delegate fields into the child as `proxyFields` entries `{delegateName, m2o, sourceField}` without overriding local fields.

- **Reads**: `Env.read` checks `m.proxyOf(field)`; when present, it reads the m2o link on the child via `readRaw` and recursively calls `read(delegate, firstLinkId, field)` (`Env.java:115-120`).
- **Writes**: `splitDelegated` (`Env.java:140-166`) partitions `vals` into local values and per-delegate values, validating each against the owner model's `FieldDef`. `create` auto-creates or updates the parent as described in §2.1; `write` resolves each child's link via `read(model, id, m2o)`, auto-creates the parent if absent, or calls `write(delegate, pids, delegatedValues)` when a single link exists (`Env.java:237-254`). Changed proxy field names are added to `changed` so triggers are enqueued (`Env.java:208,255`).
- **Compute propagation**: `buildTriggersAndRank` registers `ProxyEdge` entries and rank edges for child computes depending on proxy fields (`Registry.java:290-310`), and `queueTriggers` enqueues the affected child records when the delegate field changes (`Env.java:510-522`).

`_inherits` proxies fields only; delegate method layers are not forwarded (`AGENTS.md` §5, `docs/ARCHITECTURE.md` §2.4). Multiple delegates with colliding field names resolve in `inherits` declaration order, with local fields taking precedence.

---

## 7. External Identifiers (`XmlIds`)

`XmlIds` (`src/jodoo/core/orm/XmlIds.java:22-45`) implements Odoo external identifiers over ordinary `ir.model.data` records (`module`, `name`, `model`, `res_id`, `noupdate`, `date_init`, `date_update`). Bare names resolve to `__main__` (`XmlIds.java:55-73`). `ref` verifies the target record still exists (`XmlIds.java:85-92`); `register` is an idempotent upsert that refuses retargeting an existing `noupdate` xmlid and allows `noupdate` only to increase (`XmlIds.java:127-178`); `validateWrite` enforces uniqueness, target validity, and `noupdate` on direct writes (`XmlIds.java:180-212`); `unlink` and `forget` remove individual ids or all ids pointing to a record (`XmlIds.java:214-235`). The model is opt-in with the meta-model family; when absent, `requireModel` fails fast (`XmlIds.java:49-53`).

---

## 8. Invariant Mapping and Known Boundaries

| `AGENTS.md` §3 Invariant | Corresponding Mechanism Here |
| :--- | :--- |
| 2. Generation isolation | §1.3: `Env` pins `reg`; `bootstrap` backfills and recomputes after a generation switch |
| 3. Rank-order settlement | §3.1–3.3: `Registry.buildTriggersAndRank` + `Env.flush` |
| 4. Fail and roll back | §1.1–1.2: undo log replayed in reverse on `abort()` |
| 7. Abstract model boundary | §0: `requireConcrete` rejects record operations on abstract models |
| 8. Referential integrity and transactions | §5: two-pass `ondelete` propagation with `RESTRICT` rollback |
| 12. External identifier stability | §7: `XmlIds` uniqueness, `noupdate` protection, `env.ref` target check |

Boundaries retained from `AGENTS.md` §5: `Env` drives a store-level JDBC transaction per undo boundary, and `JdbcStore` guarantees cross-process atomic id allocation (`INSERT INTO jodoo_seq ... ON CONFLICT ... RETURNING`), row/sequence upserts and `rev`-guarded optimistic write-conflict detection via `putIfRevision`, but long-running cross-process transactions still need transaction-start version capture / `SELECT ... FOR UPDATE` row locking; cross-model dot-path dependency triggering is limited; `MANY2MANY` inverse synchronization covers explicitly declared inverse fields only; no Python translator.

---

## 9. Code Index and Verification

| Topic | Key Files |
| :--- | :--- |
| Execution environment | `src/jodoo/core/orm/Env.java` |
| Dependencies and ranks | `src/jodoo/core/Registry.java` |
| Expressions, domains, values | `src/jodoo/core/Expr.java`, `Domain.java`, `Values.java` |
| Query, recordset, aggregation, ondelete, xmlids | `src/jodoo/core/orm/Query.java`, `RecordSet.java`, `ReadGroup.java`, `OnDelete.java`, `XmlIds.java` |
| Behavioral verification | `test/jodoo/core/orm/OrmTest.java`, `XmlIdTest.java`; `test/jodoo/core/test/ExprDomainTest.java`, `ComputeConstraintTest.java`, `StoreCrudTest.java`, `InheritanceTest.java`; `test/jodoo/core/bdd/OrmBddTest.java`, `XmlidBddTest.java`; `features/orm.feature`, `features/xmlid.feature` |

Verification entry point (required to pass after any production code change):

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh
```
