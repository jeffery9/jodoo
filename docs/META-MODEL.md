# jodoo Meta-Model and Declarative Evolution

> This is an **internal technical document** of jodoo explaining the bidirectional isomorphism between `ir.model*` records and declarative `ModelDef` instances, the codec round-trip, `sync`/`define_model`/`reload`, and the boundary between Java method layers and declarative metadata. All descriptions correspond to the current implementation in `src/jodoo/core/` and are consistent with `AGENTS.md` §3 core invariants (especially 11) and §5 known semantic boundaries.
>
> **Path convention**: all source, specification, and script paths are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`).

## 0. Scope and Opt-In Entry Points

`MetaModelDefs` (`src/jodoo/core/meta/MetaModelDefs.java:17-40`) declares four `base` models:

| Model | Role | Declaration model? |
| :--- | :--- | :--- |
| `ir.model` | Describes a `ModelDef` target (`name`, `model`, `state`, `abstract`, `rec_name`, `inherit`, `inherits`, `modules`, `field_ids`, `constraint_ids`) | Yes |
| `ir.model.fields` | Describes a `FieldDef` (`name`, `model_id`, `ttype`, `required`, `readonly`, `store`, `ondelete`, `comodel_id`, `inverse`, `compute`, `depends`, `selection`, `default_value`) | Yes |
| `ir.model.constraint` | Describes a `Constraint` (`model_id`, `fields`, `method`) | Yes |
| `ir.model.data` | External identifiers (xmlid) as ordinary data records (`XmlIds`, see `docs/ORM-SEMANTICS.md` §7) | No |

The meta-model family is **opt-in**: `RegistryPresets.withMetaModels(base)` injects `MetaModelDefs.defs()` into `baseDefs` (`src/jodoo/core/http/RegistryPresets.java:19-23`); `withIrModels` and `withResModels` include it transitively (`RegistryManager.java:40-56`). `RpcServer` enforces the enablement dependency `metaModels → irModels → resModels` (`src/jodoo/core/RpcServer.java:59-71`) and constructs `MetaAdmin` when `metaModels` is true; constructing `MetaAdmin` immediately calls `meta.sync()` (`src/jodoo/core/meta/MetaAdmin.java:22-29`).

**Authority rule**: `RegistryManager` remains the runtime authority (`AtomicReference<Registry>`). Meta-model rows are its serializable declaration projection and its `reload` source; Java method layers live only in `baseDefs` and are never serialized into meta-model rows (`src/jodoo/core/meta/MetaModel.java:19-27`).

**UI layer**: `addons/base/` is a data-only Odoo-style addon (`auto_install = true`, `application = false`)
holding `ir.ui.view`, `ir.actions.act_window` and `ir.ui.menu` rows for the meta-model family and
system settings. `data/base_views.xml` defines the `Meta Models` root menu (`base.menu_meta_model`)
exposing `Models`, `Fields`, `Constraints` and `External Identifiers` in the navbar, while
`data/settings_views.xml` adds the `Settings` top app (`base.menu_system_settings`, `lucide:settings`)
with the `res_config_settings_view_form` form (`Company` and `Localization` groups), primary views,
window actions and nested Applications/Technical menus for `res.config.settings` and the `ir.*`
infrastructure models. Model declarations themselves stay in Java `baseDefs` so
`state=base`, `MetaModel.reload` and the opt-in dependency chain keep a single authority. Both
`RpcServer.handleJsonRpc` and `WebClientProtocol.callKw` route `ir.model*` mutations through
`MetaAdmin.handleRpc`, so editing meta-model records from the browser evolves the Registry.

---

## 1. Bidirectional Isomorphism

`MetaModelCodec` (`src/jodoo/core/meta/MetaModelCodec.java:20-21`) is a pure, `Store`-free codec: identity resolution between `comodel_id` and comodel names is supplied by the caller as a `Map<Integer, String>` (`MetaModelCodec.java:16-18`).

### 1.1 Encoding (`ModelDef` → rows)

| Method | Output | Encoding details |
| :--- | :--- | :--- |
| `encodeModelRow(def, state, modules)` | `ir.model` row | `name`/`model` = `def.target()`, `state` (`base`/`manual`), `abstract`, `rec_name`, `inherit` comma-separated, `inherits` as JSON (`Json.stringify(def.delegates)`), `modules` comma-separated (`MetaModelCodec.java:23-35`) |
| `encodeFieldRow(f, modelId, comodelId)` | `ir.model.fields` row | `ttype` lowercased, `ondelete` lowercased or `null`, `depends` and `selection` comma-separated, `default_value` JSON-encoded (`MetaModelCodec.java:37-54`) |
| `encodeConstraintRow(modelId, fields, method)` | `ir.model.constraint` row | `fields` comma-separated (`MetaModelCodec.java:56-62`) |

### 1.2 Decoding (rows → `ModelDef`)

`decodeModelDef(modelRow, fieldRows, constraintRows, modelNamesById)` (`MetaModelCodec.java:65-84`) reconstructs a `ModelDef` using the `model` column (fallback `name`), takes the first module from `modules` (default `"meta"`), and restores `abstract`, `rec_name`, `inherit` parents, `inherits` map, every `FieldDef` via `decodeField`, and every `Constraint`.

`decodeField(row, modelNamesById)` (`MetaModelCodec.java:87-115`) parses `ttype` (or `type` for `/admin` specs), resolves `comodel_id` through the caller's id-to-name map (rejecting unknown ids and relational fields without a comodel), restores `label`/`required`/`readonly`/`store`/`ondelete`/`inverse`/`selection`/`default_value`, and builds a `compute(expr, depends)` clause when `compute` is non-empty. Helper parsers accept either Java collections, JSON arrays/objects, or comma-separated strings (`parseList`, `parseMap`, `decodeJson` at `MetaModelCodec.java:117-165`), so the same codec serves both `ir.model*` rows and `/admin` JSON specs.

**Round-trip boundary**: `decodeModelDef` restores fields, constraints, inheritance, delegation, and `rec_name`, but **never method bodies**; `ModelDef.methods` and `Method` Java functions are outside the codec (`MetaModelCodec.java:65-84`).

---

## 2. Projection and Idempotent Sync

`MetaModel.describe()` (`MetaModel.java:39-59`) is a pure in-memory projection of `mgr.current().defs()`, labeling declarations with `i < baseDefs().size() ? "base" : "manual"` and using `-1` as a synthetic `model_id`. It performs no `Store` access.

`MetaModel.sync()` (`MetaModel.java:61-92`) projects the current generation's declarations into `Store` records inside an `Env` transaction:

1. Reads existing `ir.model` rows into `modelIds` (name → id) and `modelNames` (id → name).
2. For each `ModelDef` in `mgr.current().defs()`, creates a missing `ir.model` row or writes the encoded row to the existing id; unlinks stale `ir.model` rows not in `expected` (`MetaModel.java:70-89`).
3. `syncFields` (`MetaModel.java:94-123`) indexes existing `ir.model.fields` rows by `(model_id, name)`, creates/updates expected fields with resolved `comodel_id`, and unlinks stale fields.
4. `syncConstraints` (`MetaModel.java:125-155`) indexes existing constraint rows by `(model_id, "fields:method")` and performs the same create/update/unlink reconciliation.

Because reconciliation is keyed by stable business keys (`model`, `(model_id, name)`, `(model_id, fields:method)`), repeated `sync` calls are idempotent. `sync` is `synchronized` on `MetaModel` (`MetaModel.java:62`).

---

## 3. Record-Driven Evolution

`MetaModelMutations` (`src/jodoo/core/meta/MetaModelMutations.java:18-27`) translates `create`/`write`/`unlink` on the three declaration models into a **single atomic `ModelDef` replacement** via `meta.replaceDeclarations(next)`, which calls `mgr.replaceDeclarativeDefs(next)` followed by `sync()`, rolling back to the previous `Registry` with `mgr.rollbackTo(prev)` on any exception (`MetaModel.java:157-168`).

### 3.1 Routing

`MetaAdmin.handleRpc(env, model, method, args, kw)` (`MetaAdmin.java:33-55`) handles only `isDeclarationModel(model)` and only `create`/`write`/`unlink`; all other models and methods return `PASSTHROUGH` to ordinary `Env` execution. Successful mutations return `new RpcOutcome(result, mgr.generation())`; `create` resolves the new meta row id via `findId` (`MetaAdmin.java:89-106`). `RpcServer` consults `metaAdmin.handleRpc` before the IR, `ir.module*`, and `res.*` adapters (`RpcServer.java:106-140`).

### 3.2 Mutation Rules

| Operation | Behavior | Key Constraints |
| :--- | :--- | :--- |
| `create` on `ir.model` | Decodes inline `fields`/`constraints` into a `ModelDef` and appends it | Rejects duplicate model names against `baseDefs` and current declarations (`MetaModelMutations.java:32-44`) |
| `create` on `ir.model.fields` | Decodes a `FieldDef` and appends an extension `ModelDef.define("meta", "").inherit(target)` or replaces an existing field declaration | `model_id` must resolve to a known model; relational types require a comodel (`MetaModelMutations.java:45-49,151-161`) |
| `create` on `ir.model.constraint` | Appends a `"meta"` extension carrying `Constraint(fields, method)` | Requires non-empty `fields` and `method` (`MetaModelMutations.java:50-59`) |
| `write` | Requires exactly one id; dispatches by model | `ir.model`: base models are immutable, renaming `model` is forbidden, `rec_name`/`abstract`/`inherit`/`inherits` are updatable; `ir.model.fields`: `name`/`ttype`/`type`/`model_id` are immutable; `ir.model.constraint`: removes the old key and appends the new constraint (`MetaModelMutations.java:65-76,106-149`) |
| `unlink` | Removes matching declarations from `next` | Base models and base fields cannot be unlinked; empty extension declarations are removed (`MetaModelMutations.java:78-104,163-190,205-212`) |

All mutations are validated before `replaceDeclarations`; on failure, `rollbackTo(prev)` restores the exact previous `Registry` and the meta-model rows remain consistent with that generation (`AGENTS.md` §3 invariant 11).

---

## 4. Declarative Entry Points and Introspection

| Entry | Implementation | Effect |
| :--- | :--- | :--- |
| `MetaModel.defineModel(spec)` | `MetaModel.java:170-183` | Decodes an `ir.model`-shaped spec with inline `fields`/`constraints`, calls `mgr.addDeclaration(def)` + `sync()`, rolls back on failure |
| `MetaModel.defineField(model, spec)` | `MetaModel.java:185-198` | Decodes an `ir.model.fields`-shaped spec, calls `mgr.addField` + `sync()`, rolls back on failure |
| `MetaModel.replaceDeclarations(next)` | `MetaModel.java:157-168` | Atomic complete declaration replacement + `sync()` |
| `MetaModel.reload()` | `MetaModel.java:200-221` | Rebuilds `ModelDef`s from non-base `ir.model` rows and their field/constraint rows, then calls `replaceDeclarations(decoded)` |
| `/admin get_meta_models` | `MetaAdmin.java:60-65` | Returns `generation` + `meta.describe()` |
| `/admin define_model` | `MetaAdmin.java:66-69` | Calls `meta.defineModel(req)` and returns generation/model-count summary |
| `/admin meta_sync` | `MetaAdmin.java:70-73` | Calls `meta.sync()` |
| `/admin meta_reload` | `MetaAdmin.java:74-77` | Calls `meta.reload()` |
| `ModelIntrospector` | `src/jodoo/core/meta/ModelIntrospector.java:13-77` | Read-only `models(RegistryManager)`, `fieldMeta(Model)`, and `fieldsGet(Registry, String)` used by `/admin` and `/jsonrpc fields_get`; exposes `abstract`, `mixins`, `rec_name`, `inherit`, `inherits`, `proxy`, `related`, `ondelete`, `store` |

`RegistryManager` also exposes direct dynamic modeling APIs (`addModel`, `addMixin`, `addFields`, `setCompute`, `addMethod`, `addConstraint`, `addInherits`, `applyMixin`, `addDeclaration`, `replaceDeclarativeDefs`, `rollbackTo`) at `RegistryManager.java:116-220`. Direct `addMethod` remains the only way to inject a Java method layer after startup; `sync()` will project fields and constraints from these declarations, but not the Java function body.

---

## 5. `reload` Semantics and the Method-Layer Boundary

`reload()` filters `ir.model` rows to `!"base".equals(row.get("state"))`, decodes each with its associated `ir.model.fields` and `ir.model.constraint` rows, and calls `replaceDeclarations(decoded)` (`MetaModel.java:200-221`). Consequently:

1. **Base declarations are preserved from Java**, not reconstructed from rows: `baseDefs` (including IR, `res.*`, and all registered Java method layers) are prepended by `RegistryManager.allDefs` (`RegistryManager.java:68-74`). This is why `meta_reload` does not lose Java methods or base infrastructure (`AGENTS.md` §3 invariants 11, 13–15).
2. **Call `sync` before `reload`**: any dynamic declaration present only in memory and not yet projected into `ir.model*` rows would be lost by a `reload` (`AGENTS.md` §5).
3. **Constraint methods are references, not bodies**: a meta-model-declared `Constraint(fields, method)` only stores the method name; the Java method layer must exist in `baseDefs` or be injected via `addMethod`, otherwise `Env.flush` fails when invoking it (`AGENTS.md` §5; `docs/ORM-SEMANTICS.md` §3.3).

---

## 6. Invariant Mapping and Known Boundaries

| `AGENTS.md` §3 Invariant | Corresponding Mechanism Here |
| :--- | :--- |
| 2. Generation isolation | §3: `replaceDeclarations` publishes one new generation; in-flight `Env` stays pinned |
| 4. Fail and roll back | §3: `meta.replaceDeclarations` rolls back via `mgr.rollbackTo(prev)` on failure |
| 11. Meta-model isomorphism | §1–§5: codec round-trip, idempotent `sync`, record-driven atomic replacement, Java method layers excluded from serialization |
| 12. External identifier stability | `ir.model.data` is a data model, not a declaration model (`MetaModelDefs.java:29-40`) |

Boundaries retained from `AGENTS.md` §5: meta-model is opt-in and off by default to keep the core model count unchanged; `base` rows are read-only (`state=base`), though extension fields may override attributes; methods and constraint bodies cannot be authored through meta-model records or JSON; `reload` replays only non-base rows.

---

## 7. Code Index and Verification

| Topic | Key Files |
| :--- | :--- |
| Meta-model declarations | `src/jodoo/core/meta/MetaModelDefs.java` |
| Codec | `src/jodoo/core/meta/MetaModelCodec.java` |
| Projection, evolution, reload | `src/jodoo/core/meta/MetaModel.java`, `MetaModelMutations.java` |
| RPC and introspection | `src/jodoo/core/meta/MetaAdmin.java`, `ModelIntrospector.java`; `src/jodoo/core/RpcServer.java` |
| Generation authority | `src/jodoo/core/RegistryManager.java` |
| Behavioral verification | `test/jodoo/core/meta/MetaModelTest.java`, `MetaRpcTest.java`; `test/jodoo/core/bdd/MetaModelBddTest.java`; `features/meta_model.feature` |

Verification entry point (required to pass after any production code change):

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh
```
