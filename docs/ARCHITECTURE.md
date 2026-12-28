# jodoo Dynamic Model Runtime Architecture

> This is an **internal technical document** of jodoo, explaining the runtime form of models, the mechanism of method inheritance and overriding, and performance characteristics. Project positioning and verification entry points are in `AGENTS.md`; all conclusions are based on the current implementation in `src/jodoo/core/` and are consistent with the core invariants in `AGENTS.md` §3 and the known semantic boundaries in §5.
>
> **Path convention**: all source, specification, and script paths in this document are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`) and do not change with this document's location under `docs/`.

## 0. Scope and Glossary

| Term | Meaning |
| :--- | :--- |
| `ModelDef` | A single module's **declarative contribution** to a model (`module`, `name`, `inherit`, `delegates`, `fields`, `methods`, `constraints`, `recName`, etc.) |
| `Model` | The **immutable metadata object** produced by `Registry.compose`, containing merged fields and ordered method-layer chains; it is not a Java `Class<?>` |
| `Registry` | A complete model catalog for one **generation**, holding `Map<String, Model>` plus precomputed rank/trigger/proxy-edge tables |
| `Env` | An execution context pinned to a single `Registry` generation, carrying CRUD, Domain, computed-field settlement, constraints, and undo-log transactions |
| `Layer` | One `Model.Layer(module, Method)` entry for a method name in `Model`; a method-layer chain is an ordered `List<Layer>` |
| `Method` / `Call` | First-class function interface `Object invoke(Call, Object...)`; `Call` carries `env/model/ids/method/depth`, and `invokeSuper` descends layer by layer via `depth` |
| `Store` | Generic record store keyed by `(model, id)` with `Map<String, Object>` values; implemented by `MemoryStore` or `JdbcStore` |

Comparison baseline: in Odoo Python, during registry loading the `MetaModel` metaclass synthesizes a dynamic `class` via `type(name, bases, attrs)`; `env['model']` returns a recordset instance of that class, fields are class descriptors, and method resolution relies on MRO and `super()`.

---

## 1. Runtime Form: Metadata Object Rather Than Generated Class

### 1.1 Core Conclusion

**jodoo generates no model Java classes and executes no Python. `Model` is a pure-data metadata object, and records live as generic maps in `Store`.** Model changes require no DDL, ClassLoader, or bytecode generation; they only recompose declarations and atomically publish a new `Registry` generation.

| Layer | Carrier | Key Implementation |
| :--- | :--- | :--- |
| Declarative contribution | `ModelDef` | `src/jodoo/core/ModelDef.java:20-43`; `define`/`extend`/`inherit`/`mixin` constructors |
| Composition result | `Registry.compose(generation, defs)` | `src/jodoo/core/Registry.java:69-89` |
| Runtime object | `Model` (`final`) | `src/jodoo/core/Model.java:9-22`; holds `fields`, `methods: Map<String, List<Layer>>`, `inherits`, `proxyFields`, `constraints`, `recName` |
| Record storage | `Store` / `MemoryStore` / `JdbcStore` | `src/jodoo/core/MemoryStore.java:9-44`; `src/jodoo/core/runtime/JdbcStore.java` |
| Execution context | `Env` | `src/jodoo/core/orm/Env.java:27-35` |

**SQL injection boundary**: `JdbcStore` uses fixed `PreparedStatement` templates with bound parameters for model names, ids and JSON row values; domain expressions from HTTP/JSON-RPC are evaluated in Java by `Domain`/`Query` and never reach SQL. `PgRegistrySignal` binds `pg_notify(?, ?)` and restricts `LISTEN` channels to `[a-z_][a-z0-9_]{0,62}`. `PoolConfig.validationQuery` accepts only a single read-only numeric `SELECT` probe (`SELECT <number> [FROM <identifier>]`), rejecting stacked statements, comments and DML/DDL. Regression coverage lives in `features/sql_injection.feature` and `test/jodoo/core/bdd/SqlInjectionBddTest.java`.

### 1.2 Composition Flow

`Registry.compose` completes the following stages once per generation change (`Registry.java:73-89`):

1. Group `ModelDef` entries by `target()` into `byTarget`, distinguishing **in-place extension** (empty `name` or `name` appearing in `inherit`) from **prototype definition** (new `name` plus parent chain).
2. `resolveExtension` / `resolvePrototype` recursively resolve parent contributions (`resolveParent`), calling `merge` in the order "parent model → mixins (declaration order) → own contribution" to accumulate `Effective`.
3. `apply` writes each `Effective` into `models` as a `Model`: fields are merged with type-conflict checking; methods are appended by name as `Model.Layer`; `constraints`, `inherits`, and `recName` are written accordingly.
4. `expandDelegation` expands `_inherits`: delegate fields are registered as `proxyFields` with `{delegate, m2o, sourceField}` entries, and delegation cycles are detected; abstract models do not participate in records or delegation.
5. `buildTriggersAndRank` builds the computed-dependency graph, obtains `rank` via Kahn topological sort, constructs `triggers`, `reverseTriggers`, and `proxyEdges`, and rejects cyclic dependencies.
6. `validate` verifies `_inherit` targets, selection values, and comodel existence/non-abstractness.

The main execution entry points perform constant-time lookups on these precomputed tables:

- `Env.read`: `requireModel` → `proxyOf` → `fields.containsKey` → `readRaw`; non-stored computed fields are evaluated using the `Expr.Node` AST cached in `Env.compiled` (`Env.java:112-138`).
- `Env.invoke`: `requireConcrete(model).invoke(this, ids, method, args)` (`Env.java:441-443`).
- `Env.flush`: settles `todo` in ascending `rank` order, then executes checks via constraint methods (`Env.java:555-593`).

### 1.3 Generation Publishing and Isolation

`RegistryManager` maintains three declarative layers, `baseDefs → moduleDefs → dynamicDefs`, and publishes through `AtomicReference<Registry>` (`RegistryManager.java:18-30,93-102`):

- Each `publish` first composes a candidate `Registry` with `generation + 1`; `dynamicDefs` and the atomic reference are committed only on success, so failures never pollute the generation.
- An `Env` is pinned to a single `Registry` generation at creation; in-flight requests continue executing against the old view. New generations backfill default values for added fields and recompute computed fields via `Env.bootstrap` (`Env.java:78-105`).
- Module install/upgrade/uninstall publishes as a single atomic generation, per `AGENTS.md` §3 invariant 10.

### 1.4 Structural Diagram

```mermaid
flowchart TB
  A["ModelDef × N<br/>Declarative contributions from modules"] --> B["Registry.compose(generation, defs)<br/>Inheritance resolution / delegation expansion / rank topology"]
  B --> C["Model (final)<br/>Immutable metadata object"]
  C --> D["fields / inherits / proxyFields / constraints"]
  C --> E["methods: Map&lt;String, List&lt;Layer&gt;&gt;"]
  C --> F["Store: (model, id) → Map&lt;String, Object&gt;"]
  E --> G["Model.invoke → Layer[top] → Call.invokeSuper"]
  F --> H["Env pinned to one Registry generation<br/>RegistryManager atomic generation switch"]
```

---

## 2. Method Inheritance and Overriding

### 2.1 First-Class Function Layers

`Method` is a single-method functional interface and does not attach to any generated class (`src/jodoo/core/Method.java:3-7`):

```java
@FunctionalInterface
public interface Method {
    Object invoke(Call call, Object... args) throws Exception;
}
```

`Call` is the execution context of a single method-layer invocation (`src/jodoo/core/Call.java`): `env`, `model`, `ids`, `method`, `depth`, `args`; `call.get(field)` reads the first record's field, and the Odoo-style `self` facade (`read`, `write`, `create`, `unlink`, `vals`, `superWith`) covers recordset CRUD and `vals` delegation; `invokeSuper(args)` takes layer `depth - 1` and constructs a new `Call` to continue.

### 2.2 Layer-Chain Construction Order

`Registry.contribution` wraps each `ModelDef.methods` entry as a `LayerContribution(module, name, fn)` (`Registry.java:95-108`); `merge` appends in resolution order via `acc.methods.addAll(part.methods)` (`Registry.java:178`); `apply` repeatedly appends same-named methods to the end of `m.methods` (`Registry.java:204-206`).

The layer-chain order is therefore:

1. Parent model and its extensions (by parent chain and declaration order);
2. Multiple-parent mixins (in the order they appear in `inherit`);
3. Own declarative contributions;
4. Subsequent module extensions and dynamic `RegistryManager.addMethod` / `applyMixin` (by loading and publishing order).

`Model.methodChain(name)` returns the list of `module` labels per layer for introspection only; `module` does not participate in resolution.

### 2.3 Invocation and `invokeSuper`

`Model.invoke` always starts from the **last layer** with `depth = layers.size() - 1` (`Model.java:40-47`):

```java
int depth = layers.size() - 1;
return layers.get(depth).fn.invoke(new Call(env, this, ids, method, depth), args);
```

`Call.invokeSuper` takes `chain.get(depth - 1)` and decrements `depth` (`Call.java:27-32`); calling `invokeSuper` at `depth == 0` throws `IllegalStateException("... no super layer")` (`ComputeConstraintTest.java:110-114`).

- **Overriding**: a new contribution appends a same-named layer that becomes the new entry point; **not** calling `invokeSuper` short-circuits all lower layers.
- **Extending**: the entry layer calls `c.invokeSuper(args)` and then post-processes the return value or adds side effects.
- **Constraints**: `Constraint(fields, method)` is likewise triggered via `Env.invoke` in `Env.flush` (`Env.java:587-590`), so constraint methods share the same layer chain and `invokeSuper`.
- **RPC**: method names not dispatched natively by `/jsonrpc` fall through to `env.invoke(model, ids, method, args)` (`RpcServer.java:214-215`); following Odoo convention, `args[0]` is the record id list.

### 2.4 Semantic Comparison with Odoo

| Dimension | Odoo Python | jodoo |
| :--- | :--- | :--- |
| Method host | Attributes of the `type()`-synthesized class | Ordered `List<Layer>` in `Model.methods` |
| Override semantics | Subclass redefinition replaces the parent attribute | **Layer append**; the newest layer is the entry point, lower layers are retained |
| Resolution algorithm | C3 linearization MRO | Declaration/composition order; no MRO computation |
| Calling parent | `super().method(...)` (dynamic MRO lookup) | `call.invokeSuper(args)` (layer-by-layer `depth - 1`) |
| Complete override | Omit `super()` | Omit `invokeSuper()` |
| Bottom boundary | `super()` reaches `object` and errors | `depth == 0` throws `IllegalStateException` |
| Method body source | Python module source (can come from module files) | In-process Java `Method` functions (`baseDefs` / dynamic `addMethod`) |
| Computed-field rules | Python method bodies | `FieldDef.compute` is an `Expr` DSL string that can be rewritten dynamically |
| `_inherits` methods | Not copied to the child model; forwarded by the delegate record | Only fields and trigger edges are proxied; method layers are not forwarded (consistent with `AGENTS.md` §5) |

### 2.5 Code Examples

Base model and in-place extension declared as JDM model classes (`docs/DEVELOPER-MODEL-API.md`):

```java
public class SaleOrder extends Record<SaleOrder> {
    public static final String _name = "sale.order";
    public static final Field<String> state = fields.Char();

    public String action_confirm() throws Exception {
        set(state, "confirmed");
        return "confirmed";
    }
}

// A subsequent extension class appends one layer to the method chain
public class SaleOrderExt extends Record<SaleOrderExt> {
    public static final String _inherit = "sale.order";

    public String action_confirm() throws Exception {
        return invokeSuper() + "+";
    }
}
```

Invoking `env.invoke("sale.order", List.of(id), "action_confirm")` returns `"confirmed+"`
(`test/fixtures/addons/model_api_demo` and `model_api_ext` exercise the same layer composition).

Multiple-mixin order (`MixinTest.java:150-168`): `t.m1.act → "m1"`, `t.m2.act → invokeSuper + "m2"`, `t.doc.act → invokeSuper + "doc"`; result `"m1m2doc"`, `methodChain("act") == ["a","a","b"]`.

Runtime overriding (`EvolutionTest.java:73-82`): `addMethod("sale.order", "action_confirm", (c, a) -> c.invokeSuper(a) + "!")` publishes a new generation; chain length grows from 2 to 3 and the result becomes `"confirmed+!"`; the old `Env` still executes against the old generation.

### 2.6 Known Boundaries

1. **No layer-removal or replacement API**: same-named contributions are always appended; previously registered lower layers cannot be removed; `RegistryManager` also has no API to delete a model or field.
2. **Method bodies cannot be defined as data**: `MetaModelCodec.decodeModelDef` (`MetaModelCodec.java:65-84`) restores only fields, constraints, inheritance, and `rec_name` from `ir.model` / `ir.model.fields` / `ir.model.constraint`; Java method bodies required by constraints and custom methods can only come from `baseDefs` or in-process `addMethod`. See `AGENTS.md` §3 invariant 11 and §5.
3. **Computed fields and methods are driven differently**: `Expr` expressions can be rewritten online via `setCompute` / `ir.model.fields.compute` with cached compilation (`Expr.java:9-26`, `Env.java:34`); method layers must be Java function objects.
4. **`_inherits` does not forward methods**: proxy field reads/writes and trigger propagation are implemented in `Env` and `Registry`; delegate model methods do not automatically appear on the child model.

### 2.7 Java Developer Model API (R51)

The typed developer surface is a projection onto the same method layers: model classes declaring static `_name`/`_inherit` attributes and listed explicitly through `AddonCode.modelClasses()` or `manifest.toml model_classes` are compiled by `ModelClassCompiler` (`src/jodoo/core/module/ModelClassCompiler.java`) into ordinary `ModelSpec` / `ExtensionSpec` / `MethodSpec` records; static `_inherits` `Map<String,String>` entries compile to `ModelDef` delegation links handled by the existing `Registry.expandDelegation` proxy-field mechanism, and static `_transient`/`_transient_max_hours`/`_transient_max_count`/`_immutable`/`_rec_names_search` flags compile to existing `ModelDef` flags. Public instance methods become `MethodKind.RECORD` layers, public instance `CrudMethods.BASE` methods become `UNDECLARED` CRUD override layers, and public static methods with injected `Env` become `MethodKind.MODEL` layers through `RecordAdapters`; `Record.invokeSuper()` delegates only to `Call.invokeSuper` during layer dispatch. `Field.computeMethod` binds a public instance compute method (value-returning or void self-assigning, declared on the model or inherited from a public or package-private non-model Java superclass, with return type validated against the field type and reflection accessibility handled by `RecordAdapters`) evaluated by `Env.evaluateCompute`/`evaluateComputeBatch`/`precomputeVoidNonStored` in `flush()` (stored, void batch once) or `read()`/`searchRead()` (non-stored, void batched per read batch) with the existing trigger/rank graph and a `ComputeFrame` for self-assignments, and extension compute overrides wrap the base layer. `Record<T>` and `ModelSet<T>` live in `jodoo.core.orm` and read/write exclusively through `Env`; `get`/`set`/`write`/`unlink`/`read`/`getRaw`/`nameGet` and `ModelSet` helpers (`searchRead`/`readGroup`/`nameSearch` included) route through CRUD overrides with a per-model read-override depth guard preventing recursion, typed `getMany2one`/`related` accessors validate comodel existence and return typed recordsets, and typed `setMany2one`/`setRelated` enforce comodel and `Env` identity. `ModelClassCompiler` validates CRUD parameter counts, parameter types and return types plus compute return types, and `RecordAdapters` supports three- or four-parameter `name_search` overrides. `ModelAttributes`, `SqlConstraint`, `Constraint`, `Field<T>`, `fields` and `ModelApiSchema` live in `jodoo.core.model`. `@Constraint` methods add `jodoo.core.meta.Constraint` entries to the owning `ModelDef` and run through the existing `Env.flush` constraint layer. `ModelApiSchema` and the `jdm_model_schema` RPC/webclient method expose metadata documents (`kind`, `json_schema_dialect`) with embedded JSON Schema payloads (`json_schema` carrying `$schema`) and per-source `annotation_sources` without a dedicated admin route; declaration origin/class metadata is carried on `ModelDef.annotations`/`annotationSources` and projected into `Model.annotations`/`annotationSources` by `ModelIntrospector`. Registry composition, generation pinning, `ownedModels` cleanup, existing RPC dispatch and browser assets are unchanged. See `docs/DEVELOPER-MODEL-API.md`.

---

## 3. Performance Characteristics

### 3.1 Complexity Model

| Phase | Operation | Complexity |
| :--- | :--- | :--- |
| Generation change (not on the request hot path) | Full `Registry.compose` recomputation | O(number of declarations × fields/methods + dependency graph size) |
| Runtime | `Model.invoke` entry lookup | O(1) map lookup + last-element index |
| Runtime | Each `invokeSuper` layer | O(1), one `Call` allocation and `depth - 1` index |
| Runtime | `Env.read` metadata resolution | O(1) map lookup; computed fields use cached AST per `Env` |
| Runtime | `Env.search` | O(records in model × domain evaluation) |
| Runtime | `Env.create` / `write` | O(model field count + trigger and proxy-edge propagation) |

### 3.2 Microbenchmark Measurements

Environment: JDK 17.0.4.1, single thread, synthetic model with 211 fields / 21 method layers and 5,000 rows; one-off microbenchmark used to establish magnitudes and bottleneck attribution, not a production-load conclusion.

| Operation | Measured Time |
| :--- | :--- |
| 1-layer method invocation (including `List.of(1)` and Integer boxing) | **44 ns/call** |
| 2-layer method invocation without super | **45 ns/call** |
| Full 21-layer super chain | **260 ns/call** (~12 ns/layer) |
| `env.read` single field (warmed up, 210-field row) | **232 ns/call** |
| `MemoryStore.get` single row (same scale row) | **232 ns/call** |
| `env.read` 5,000 rows × 1 field (not fully warmed up) | **27 ms** (5.4 µs/call) |
| `env.create` 5,000 rows (211-field model) | **795 ms** (159 µs/row) |
| `env.search` 5,000 rows, 1 domain leaf | **93 ms** (18.6 µs/row) |
| Single-generation full `compose` (~220 `ModelDef`, warmed up) | **425 µs/call** |
| First `compose` (21 defs / 211 fields, including JIT warm-up) | **9 ms** |

**Conclusion**: ordered function-layer chains and immutable metadata are on the order of tens of nanoseconds and are not the bottleneck; the entire 232 ns of `env.read` comes from `MemoryStore.get`'s defensive full-row copy, making metadata resolution unmeasurable. Real cost is concentrated in storage and query implementation (3–4 orders of magnitude above method invocation) and in full recomputation during generation changes.

### 3.3 Hotspot Attribution

1. **Full-row copy + global lock**: `MemoryStore.get` copies the entire row with `new LinkedHashMap<>(rec)` on every read, and `get/put/ids/delete` are all `synchronized` (`MemoryStore.java:14-43`); `JdbcStore` likewise performs per-row `SELECT data ...` (`JdbcStore.java:46-49`).
2. **Write-time field and table scans**: `validateRequired` iterates all fields of the model (`Env.java:486-494`); `queueTriggers` performs a `store.ids(pe.child())` full-table scan for each `_inherits` proxy edge (`Env.java:511-522`); `flush` selects the minimum-rank key from `todo` on each round (`Env.java:555-593`).
3. **Unindexed queries**: `Env.search` fetches `store.ids(model)` and evaluates `Query.match` row by row (`Env.java:347-352`), rebuilding `effectiveDomain` and recursively parsing prefix domains for each row (`Query.java:55-57`, `Domain.java:13-58`); `unlinkCascade` also scans all models × fields for incoming references (`Env.java:313-339`).
4. **Interpreted expression evaluation**: `FieldDef.compute` compiles to AST lambdas but is still evaluated row by row, with `Values.path` recursively calling `Env.read`; cost grows linearly with row count for compute-heavy fields.

**Status update (R1/R2/R13)**: the measurements above are the original baseline. `MemoryStore` now uses lock-free per-model `ConcurrentHashMap` tables with immutable copy-on-write rows (`Store.java`, `MemoryStore.java`), and `Env.readRaw` uses `Store.getField`, so reads no longer copy whole rows. `Env.bootstrap` settles once per `(Registry, Store)` with batched `Store.getAll`, `Registry` precomputes `requiredFields`/`incomingReferences`, and `Env` uses operation-scoped prefetch. Remaining hotspots are unindexed `search` scans and `unlinkCascade` `store.ids(owner)` calls; see `docs/ROADMAP.md` R3/R4 and `docs/BENCHMARK.md`.

### 3.4 Architectural Benefits and Costs

- **Benefits**: no dynamic class generation or class-loading overhead, no dynamic-class GC pressure, lock-free metadata reads thanks to immutability, and generation isolation avoids locking/blocking in-flight requests during schema changes.
- **Costs**: `RegistryManager.publish` keeps appending to `dynamicDefs` and recomposes in full (`RegistryManager.java:93-102`) without declaration merging; the more online changes occur, the more `compose` time grows approximately linearly, and old-generation metadata survives as long as in-flight `Env` instances hold it.

### 3.5 Optimization Route (Without Changing the Architecture)

| Priority | Measure | Goal |
| :--- | :--- | :--- |
| 1 | Immutable / copy-on-write rows (R1 closed); add lightweight `(model, field)` indexes and `ids` caches (R3) | Full-row copies on reads eliminated; replace full-table scans in `search` |
| 2 | Precompute `validateRequired` required-field sets, `queueTriggers` proxy edges, and trigger targets into `Registry` | Eliminate repeated field traversal and full-table scans on writes |
| 3 | Merge incremental declarations for the same model in `dynamicDefs`, or implement incremental `compose` | Reduce generation-switch cost from O(cumulative changes) to O(affected models) |
| 4 | Push domain and `rank`/`order` down to SQL `WHERE` / `ORDER BY` in `JdbcStore` | Avoid fetching all primary keys via `ids()` followed by per-row `SELECT` |

---

## 4. Mapping to Core Invariants

| `AGENTS.md` §3 Invariant | Corresponding Mechanism Here |
| :--- | :--- |
| 1. No model class generation | §1.1–1.2: `Model` metadata object + generic map in `Store` |
| 2. Generation isolation | §1.3: `AtomicReference<Registry>` + `Env` pinned to one generation |
| 3. Rank-order settlement | §1.2 stage 5, `Env.flush` |
| 7. Abstract model boundary | §1.2 stage 4, §2.2: mixins contribute only metadata (including method layers) |
| 11. Meta-model isomorphism | §2.6 boundary 2: Java method layers live only in `baseDefs`, not serialized into the meta-model |
| 12. External identifier stability | Orthogonal to runtime form; see `AGENTS.md` §3 invariant 12 |

The full list of known semantic boundaries is in `AGENTS.md` §5; this document adds the execution semantics of method-layer chains (§2) and performance magnitudes (§3).

---

## 5. Code Index and Verification

| Topic | Key Files |
| :--- | :--- |
| Declaration and composition | `src/jodoo/core/ModelDef.java`, `Model.java`, `Registry.java`, `RegistryManager.java` |
| Method layers | `src/jodoo/core/Method.java`, `Call.java`; `src/jodoo/core/orm/Env.java`; Java model classes `src/jodoo/core/model/` (`ModelAttributes.java`, `SqlConstraint.java`, `Constraint.java`, `Field.java`, `fields.java`, `ModelApiSchema.java`), `src/jodoo/core/orm/` (`Record.java`, `ModelSet.java`, `RecordAdapters.java`), `src/jodoo/core/module/ModelClassCompiler.java` |
| Expressions and queries | `src/jodoo/core/Expr.java`, `Domain.java`, `Values.java`; `src/jodoo/core/orm/Query.java` |
| Storage | `src/jodoo/core/Store.java`, `MemoryStore.java`; `src/jodoo/core/runtime/JdbcStore.java` |
| Meta-model codec | `src/jodoo/core/meta/MetaModelCodec.java`, `MetaModel.java` |
| Immutable builder pattern (§6) | `src/jodoo/core/http/ServerConfig.java`, `src/jodoo/core/worker/WorkerConfig.java`, `src/jodoo/core/runtime/PoolConfig.java`, `src/jodoo/core/FieldDef.java`, `src/jodoo/core/ModelDef.java`, `src/jodoo/core/module/ModuleManifest.java` |
| Behavioral verification | `test/jodoo/core/test/InheritanceTest.java`, `MixinTest.java`, `EvolutionTest.java`, `ComputeConstraintTest.java`, `Fixtures.java`; `features/inheritance.feature`, `features/dynamic_schema.feature` |

Verification entry point (required to pass after any production code change):

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh
```

> This document describes only implemented mechanisms and introduces no new `main` demonstration entry point or third-party dependency; the microbenchmarks were one-off measurements and are not committed to repository source.

---

## 6. Immutable Builder Pattern

> Cross-cutting construction convention used by **six production classes** across `jodoo.core`, `jodoo.core.http`, `jodoo.core.worker`, `jodoo.core.runtime`, and `jodoo.core.module`. Because the project targets pure JDK 17 with zero third-party dependencies, these builders are hand-written rather than generated by Lombok or Java records.

### 6.1 Why Builders Are the Uniform Construction Mechanism

1. **Wide parameter surfaces**: `ServerConfig`, `WorkerConfig`, and `PoolConfig` each carry 11–12 settings. A positional constructor would be unreadable at call sites and would break every caller whenever a setting is added; a builder lets callers name only the settings they override.
2. **Declarative metadata assembly**: `FieldDef`, `ModelDef`, and `ModuleManifest` are assembled by incremental registration (`field`, `method`, `constraint`, `depends`, `model`, `data`). The fluent API mirrors Odoo's declarative model and module syntax without generating Java classes for models.
3. **Immutable, always-valid published objects**: every target class is `final`, has a `private` constructor taking its `Builder`, exposes only `final` fields and no setters, and is published exclusively through `build()` after validation. Configuration and metadata objects can therefore be shared across threads and `Registry` generations without defensive copying at every use site.

### 6.2 Two Families of Builders

| Family | Classes | Entry point | Builder state | Validation point | Copy-with |
| :--- | :--- | :--- | :--- | :--- | :--- |
| Configuration value objects | `ServerConfig` (`src/jodoo/core/http/ServerConfig.java:4-90`), `WorkerConfig` (`src/jodoo/core/worker/WorkerConfig.java:6-107`), `PoolConfig` (`src/jodoo/core/runtime/PoolConfig.java:4-81`) | `builder()` / `defaults()` | Mutable fields with defaults; optional identity (`ownerId` defaults to `"worker-" + UUID.randomUUID()` at `WorkerConfig.java:70`) | `build()` before publication (`ServerConfig.java:80-89`, `WorkerConfig.java:96-105`, `PoolConfig.java:75-79` → `validate()` at `:37-46`) | `toBuilder()` on `ServerConfig` (`:47-53`) and `WorkerConfig` (`:48-54`) |
| Declarative metadata definitions | `FieldDef` (`src/jodoo/core/FieldDef.java:9-110`), `ModelDef` (`src/jodoo/core/ModelDef.java:20-152`), `ModuleManifest` (`src/jodoo/core/module/ModuleManifest.java:47-162`) | `FieldDef.of(name, type)` (`:41`), `ModelDef.define/extend/mixin/inherit` (`:45-59`), `ModuleManifest.builder(name)` (`:64`) | Identity fields (`name`, `type`, `module`) are `final` and required at Builder construction; optional fields and collections accumulate | `FieldDef.Builder` constructor validates the field name regex (`:85-89`); `ModelDef.build()` enforces pure-extension `inherit` (`:146-150`); `ModuleManifest.build()` calls `validate()` (`:81-107,156-160`) | `ModelDef.withModule(module)` (`:73-98`); `FieldDef.fromMap` (`:44-60`) constructs through the same builder |

### 6.3 Mechanics

Every builder follows the same four-step lifecycle, illustrated here with `WorkerConfig`:

```mermaid
flowchart TB
  A["JodooConfig.resolve<br/>29-key overlay: defaults → properties → env → -D"]
  B["WorkerConfig.builder()<br/>12 mutable fields initialized with defaults"]
  C["Fluent setters (return this)<br/>no validation, any order"]
  D["WorkerConfig.build()<br/>3 invariant groups → IllegalArgumentException on failure"]
  E["private WorkerConfig(Builder)<br/>field-by-field copy into private final fields"]
  F["Immutable WorkerConfig<br/>shared by WorkerPool / JobQueue / Worker"]
  G["toBuilder()<br/>copy-with for per-member ownerId"]
  A --> B --> C --> D --> E --> F
  F --> G --> B
```

1. **Defaults live on the Builder fields**, not in the target constructor: `WorkerConfig.java:70-81`, `ServerConfig.java:56-66`, `PoolConfig.java:49-60`. `defaults()` is simply `new Builder().build()` (`WorkerConfig.java:45`, `ServerConfig.java:32`, `PoolConfig.java:33`). Note that `WorkerConfig.Builder.ownerId` is initialized at `new Builder()` time, so each `defaults()` call produces a distinct owner identity; `ServerConfig.Builder.workers` derives its default from `Runtime.getRuntime().availableProcessors()` clamped to `[4, 32]` (`ServerConfig.java:64`).
2. **Setters are fluent and unvalidated**: each returns `this`, permitting arbitrary call order and leaving the Builder able to hold temporarily invalid intermediate values. Metadata builders additionally expose accumulation and reset helpers such as `inherit`, `field`, `clearFields`, `clearConstraints`, `isEmpty` (`ModelDef.java:116-144`) and `data(...)` overloads (`ModuleManifest.java:142-154`).
3. **`build()` is the single validity gate**: `WorkerConfig.Builder.build()` checks `ownerId` non-blank, four positive limits, and timing/attempt bounds (`WorkerConfig.java:96-105`); `ServerConfig.Builder.build()` checks host, port range, limits, timeouts, and body cap (`ServerConfig.java:80-89`); `PoolConfig.Builder.build()` constructs then calls `validate()` for cross-field rules such as `0 <= minIdle <= maxSize` and `idleTimeoutMs <= maxLifetimeMs` (`PoolConfig.java:37-46,75-79`). Because the instance never escapes before validation, the effect is identical: no invalid value object is published. `JodooConfig` delegates numeric range errors directly to these `build()` methods (`docs/CONFIGURATION.md` §4).
4. **The private constructor copies Builder state**: `WorkerConfig.java:30-43`, `ServerConfig.java:26-30`, `PoolConfig.java:18-31`, `FieldDef.java:23-37`, `ModelDef.java:32`, `ModuleManifest.java:47`. Metadata builders defensively copy collections via `List.copyOf` / `Map.copyOf` or equivalent at construction (for example `FieldDef.java:33,36`), so mutating a Builder after `build()` cannot alter a published `FieldDef`.

### 6.4 Copy-With Derivation

To derive a variant that changes one or two fields while preserving the rest, the immutable object hands out a fresh Builder pre-populated from its own fields:

- `WorkerPool` creates one `WorkerConfig` per in-JVM member with a unique lease owner while sharing all limits (`src/jodoo/core/worker/WorkerPool.java:37-41`): `config.toBuilder().ownerId(config.ownerId() + "-" + i).build()`.
- `ModelDef.withModule(module)` re-attributes a definition to another module while copying its `inherit`, `delegates`, `fields`, `methods`, and `constraints` (`src/jodoo/core/ModelDef.java:73-98`).

`toBuilder()` explicitly copies `ownerId` rather than letting the Builder's random-UUID default apply; this is what keeps derived pool members identifiable and distinct (`docs/CONFIGURATION.md` §3, `worker.ownerId`).

### 6.5 Boundaries and Caveats

- **Builders are mutable, not thread-safe, and not frozen after `build()`**: a single Builder can produce multiple instances. This is safe for the current field types (primitives, `String`, immutable metadata objects, or defensively copied collections); adding a mutable collection field to a configuration builder would require a defensive copy in the private constructor.
- **Absolute bounds only in configuration builders**: `WorkerConfig.Builder.build()` validates each lower bound but does not enforce cross-field relationships (for example `maxPerKind` vs `maxWorkers`, or `leaseMillis` vs `pollIntervalMillis`). `PoolConfig.validate()` is the only configuration validator that checks cross-field invariants (`PoolConfig.java:37-46`).
- **Validation timing differs within the metadata family**: `FieldDef` validates identity at Builder construction and derives defaults (`label`, `ondelete`) in its private constructor (`FieldDef.java:25-39,85-89`); `ModelDef` checks the pure-extension rule in `build()` (`ModelDef.java:146-150`); `ModuleManifest` runs full dependency/exclusion/data-row validation in `validate()` (`ModuleManifest.java:81-107`).
- **No reflection, annotation processing, or external builder generator**: all six builders are ordinary Java source, consistent with `AGENTS.md` §3 invariants.

### 6.6 Code Index

| Topic | Key Files |
| :--- | :--- |
| Configuration builders | `src/jodoo/core/http/ServerConfig.java`, `src/jodoo/core/worker/WorkerConfig.java`, `src/jodoo/core/runtime/PoolConfig.java` |
| Metadata builders | `src/jodoo/core/FieldDef.java`, `src/jodoo/core/ModelDef.java`, `src/jodoo/core/module/ModuleManifest.java` |
| Builder consumers | `src/jodoo/core/config/JodooConfig.java` (`resolve`, `:162-189`), `src/jodoo/core/worker/WorkerPool.java` (`:37-41`), `src/jodoo/core/FieldDef.java` (`fromMap`, `:44-60`) |
| Behavioral verification | `test/jodoo/core/worker/WorkerTest.java` (`:94-97` builder validation), `test/jodoo/core/bdd/ConfigurationBddTest.java`, `features/configuration.feature` |
