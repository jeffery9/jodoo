# jodoo Module Lifecycle and Catalog Synchronization

> This is an **internal technical document** of jodoo explaining `ModuleManifest`/`ModuleGraph` dependency topology, the register/install/upgrade/uninstall lifecycle, and bidirectional synchronization with the `ir.module*` catalog. All descriptions correspond to the current implementation in `src/jodoo/core/` and are consistent with `AGENTS.md` §3 core invariants (especially 10, 12, 15) and §5 known semantic boundaries.
>
> **Path convention**: all source, specification, and script paths are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`).

## 0. Scope and Opt-In Entry Points

Business module lifecycle lives in `jodoo.core.module` (`ModuleManager`, `ModuleManifest`, `ModuleGraph`, `ModuleSpec`, `ModuleAdmin`, `ModuleMetaAdmin`) and is independent of the `ir.module*` catalog declarations in `jodoo.core.ir` (`IrModuleDefs`, `IrModuleService`). The catalog layer is opt-in through `RegistryPresets.withIrModels` / `withResModels` (`src/jodoo/core/http/RegistryPresets.java:25-35`).

`ModuleMetaAdmin` implements `IrModuleService.Catalog` and bridges the two layers: it registers itself as a `ModuleManager.onChange` listener, projects the catalog into `ir.module*` records after every successful change, and routes `button_immediate_*` calls back to `ModuleManager` (`src/jodoo/core/module/ModuleMetaAdmin.java:19-36`). `RpcServer` dispatches `/jsonrpc` to `MetaAdmin` → `IrAdmin` → `ModuleMetaAdmin` → `ResAdmin` in order, and `/admin` to `ModuleAdmin` → `ModuleMetaAdmin` → `MetaAdmin` → `IrAdmin` → `ResAdmin` (`src/jodoo/core/RpcServer.java:106-140,223-250`).

---

## 1. Module Declarations

### 1.1 `ModuleManifest`

`ModuleManifest` (`src/jodoo/core/module/ModuleManifest.java:17-62`) mirrors Odoo's `__manifest__.py`: `name`, `version`, `summary`, `shortDesc`, `description`, `author`, `license`, `category`, `application`, `depends`, `excludes`, `autoInstall`, `models: List<ModelDef>`, and `data: List<DataRow>`. A `DataRow` carries an optional `xmlId`, `model`, immutable `values`, and `noupdate` (`ModuleManifest.java:21-30`).

`validate()` (`ModuleManifest.java:81-107`) enforces pattern `[a-z][a-z0-9_]*` for the module name and dependencies, numeric dotted versions, no self-dependency or duplicate dependencies, no self-exclusion or duplicate exclusions, and a non-blank `model` on every data row. `attributed()` returns a copy with every `ModelDef` tagged with `withModule(name)` (`ModuleManifest.java:71-79`).

### 1.2 `ModuleSpec` (JSON / Map Declarations)

`ModuleSpec.fromMap` (`src/jodoo/core/module/ModuleSpec.java:16-38`) parses `/admin register_module` and `/admin update_module` payloads into a `ModuleManifest`, including `depends`, `excludes`, `auto_install`, `models` (name, abstract/mixin, `rec_name`, `inherit`, `inherits`, `fields`, `constraints`), and `data` (`xml_id` or `id`, `model`, `values`, `noupdate`). The inline `modelFromMap` (`ModuleSpec.java:40-56`) constructs `ModelDef` contributions **without method layers**: JSON-declared modules can declare fields, constraints, inheritance, and initialization data, but Java `Method` bodies must come from a Java `ModuleManifest` (`AGENTS.md` §5).

---

## 2. Dependency Topology

`ModuleGraph` (`src/jodoo/core/module/ModuleGraph.java:11-51`) provides two pure functions:

- `order(catalog, targets)` DFS-visits each target's transitive `depends` dependencies first, rejecting unknown modules (`"unknown module"`), missing dependencies (`"missing dependency ... required by ..."`), and cycles (`"cyclic module dependency"`). `visiting` detects cycles and `visited` avoids duplicate emission, so the result is a topological install order.
- `installedDependents(catalog, installed, name)` returns already-installed modules that directly depend on `name`, used for reverse-dependency protection on uninstall (`ModuleGraph.java:24-33`).

`ModuleGraph` does not evaluate `excludes` during installation; `excludes` is declared on `ModuleManifest` and projected into `ir.module.module.exclusion` rows (`IrModuleService.syncLinks`).

---

## 3. Lifecycle Operations

`ModuleManager` (`src/jodoo/core/module/ModuleManager.java:26-40`) owns `catalog: Map<String, ModuleManifest>`, `installed: Set<String>`, `installOrder: List<String>` (topological installation order), `installedData: Map<String, List<DataRef>>` (records created by each module's `data`), and `listeners: List<Consumer<ModuleManager>>`. All public methods are `synchronized`; every successful catalog or lifecycle change calls `notifyChange()` (`ModuleManager.java:47-61`).

| Operation | Behavior | Atomicity / Failure |
| :--- | :--- | :--- |
| `register(manifest)` | Calls `attributed()` and inserts into `catalog` without installing; notifies listeners (`ModuleManager.java:63-71`) | Rejects duplicate module names |
| `update(manifest)` | Replaces `catalog` entry; if installed, calls `upgrade(name)`, otherwise notifies (`ModuleManager.java:73-82`) | Same validation as `register` |
| `install(names...)` / `enable(names...)` | Computes `ModuleGraph.order`, filters out already-installed modules, publishes all installed `ModelDef` in `depends` order via `manager.setModuleDefs`, then calls `Env.bootstrap(next, store)` and creates `data` rows, registering `name + "." + row.xmlId()` through `XmlIds.register` (`ModuleManager.java:84-135`) | On `compose` failure, `manager.rollback(previous, previousDefs)`; on data failure, deletes recorded `DataRef` entries in reverse order and rolls back the `Registry` generation, throwing `IllegalStateException("module installation failed: ...")` |
| `installAuto()` / `installAuto(excluded)` | Installs all `autoInstall` modules not yet installed plus their dependencies, excluding explicitly disabled names (`ModuleManager.java:147-160`) | Delegates to `install` |
| `restore(store)` | Reads `ir.module.module` rows: installs persisted `installed` names, then runs `installAuto` with persisted non-installed names excluded; on a fresh store with no rows, installs `auto_install` modules (`ModuleManager.java:162-189`) | Delegates to `install`; an explicitly uninstalled `auto_install` module is not re-enabled on restart |
| `uninstall(name)` / `disable(name)` | Rejects if not installed or if `installedDependents` is non-empty; publishes `defsFor(nextOrder)` without `name`, then deletes `installedData.get(name)` rows in reverse order (`ModuleManager.java:145-176`) | Rolls back to `previous` generation on `compose` failure; reverse-dependency check occurs before any change |
| `upgrade(name)` | Re-publishes current `installOrder` via `setModuleDefs`, runs `Env.bootstrap`, and reloads only `data` rows that have an `xmlId`: skips `noupdate` rows (promoting the xmlid to `noupdate` when the upgrade declares it), writes existing unprotected targets, or creates missing rows and registers xmlids (`ModuleManager.java:178-213`) | Deletes newly created `DataRef` entries in reverse order and rolls back to `previous` on failure |

`defsFor(order)` concatenates `catalog.get(name).models` plus the Java `AddonPackage.codeModels` / `codeExtensions` / `codeMethods` contributions and the explicitly declared static-`_name`/`_inherit` model classes compiled by `ModelClassCompiler` (`AddonPackage.modelClasses(addon)` from `AddonCode.modelClasses()` and `manifest.toml` `model_classes`) of each installed addon in topological order, and `handlersFor(order)` merges `AddonPackage.codeServerActions` into an immutable `ServerActionHandler` map. `RegistryManager.setModuleDefs(defs, handlers)` publishes that complete set plus `dynamicDefs` as one atomic generation, and `rollback` restores `previous.serverActions` from the old generation. Compiled `AddonCode` classes are resolved only for modules in the active order (`hooksFor` / `defsFor` / `ownedModels` / `handlersFor`), so disabled addons are never instantiated and their `ir.actions.server` handlers are withdrawn. In-flight `Env` instances pinned to the old generation remain valid throughout (`AGENTS.md` §3 invariant 10).

**Data cleanup boundary**: uninstall removes only `DataRef` records created by `data` (and their xmlid rows). User-created records of the module's models and `ondelete` propagation are not cascaded on uninstall (`AGENTS.md` §5; see `docs/ROADMAP.md` R8).

---

## 4. `ir.module*` Catalog Synchronization

`IrModuleDefs` (`src/jodoo/core/ir/IrModuleDefs.java:15-50`) declares four `base` models: `ir.module.category`, `ir.module.module`, `ir.module.module.dependency`, and `ir.module.module.exclusion`. `STATES` follows Odoo 19 (`uninstallable`, `uninstalled`, `installed`, `to upgrade`, `to remove`, `to install`), with dependency/exclusion rows adding `unknown` (`IrModuleDefs.java:21-30`).

### 4.1 Projection

`IrModuleService.sync(env, catalog)` (`src/jodoo/core/ir/IrModuleService.java:98-150`) is idempotent and performs five steps:

1. `syncCategories` (`IrModuleService.java:152-179`) splits `ModuleManifest.category` on `" / "` into a category path and creates/updates `ir.module.category` parent chains accordingly.
2. Upserts `ir.module.module` rows keyed by `name` with `shortdesc`, `summary`, `description`, `author`, `license`, `application`, `auto_install`, `installed_version`, `latest_version`, `category_id`, and `state`; preserves pending states (`to install`/`to remove`/`to upgrade`) via `pendingMatches` until the actual installation state changes (`IrModuleService.java:106-135,273-277`).
3. `syncLinks` (`IrModuleService.java:181-210`) reconciles dependency and exclusion rows by `(module_id, name)` and unlinks stale rows.
4. `refreshLink` (`IrModuleService.java:212-225`) derives `depend_id`/`exclusion_id` and `state` from the `ir.module.module` row with the same `name`, or sets `state="unknown"` when no such row exists.
5. `refreshXmlIds` (`IrModuleService.java:74-96`) derives `ir.module.category.xml_id` from `ir.model.data` rows pointing to categories, and returns projection counts.

`ModuleMetaAdmin.sync()` calls `IrModuleService.sync(Env.bootstrap(manager.current(), store), this)` and is registered via `modules.onChange(m -> sync())` (`ModuleMetaAdmin.java:27-58`). Therefore every `register`/`update`/`install`/`uninstall`/`upgrade` projects automatically.

### 4.2 Catalog Constraints and Semantic Methods

`IrModuleDefs` declares three Java constraint methods (`IrModuleDefs.java:67-71,108-112,135-139`) backed by `IrModuleService`:

- `_check_parent_not_circular` → `checkCategoryParent` (`IrModuleService.java:39-51`);
- `_check_name_uniq` → `checkModuleNameUnique` (`IrModuleService.java:53-60`);
- `_check_unique` → `checkLinkUnique` on `(module_id, name)` (`IrModuleService.java:62-72`).

`IrModuleService.handleRpc` (`IrModuleService.java:254-271`) implements `button_install` → `"to install"`, `button_uninstall` → `"to remove"`, `button_upgrade` → `"to upgrade"`, and `all_dependencies` (transitive map of module name → direct dependency names, `IrModuleService.java:227-252`).

`ModuleMetaAdmin.handleRpc` (`ModuleMetaAdmin.java:60-82`) intercepts `button_immediate_install`, `button_immediate_uninstall`, and `button_immediate_upgrade` on `ir.module.module`, resolves the module `name` from the record id, and calls `modules.install` / `uninstall` / `upgrade`; other methods delegate to `IrModuleService.handleRpc` or return `PASSTHROUGH`. `/admin sync_ir_modules` triggers an explicit `sync()` with the current `generation` (`ModuleMetaAdmin.java:84-90`).

---

## 5. `/admin` Module Actions

`ModuleAdmin.handle` (`src/jodoo/core/module/ModuleAdmin.java:23-64`) maps `/admin` actions to `ModuleManager` and returns `null` for unknown actions:

| Action | Delegation |
| :--- | :--- |
| `get_modules` | `introspect()`: `generation`, `installed`, and per-module name/version/state/depends/auto_install/models/data counts (`ModuleAdmin.java:66-84`) |
| `register_module`, `update_module` | `ModuleSpec.fromMap(req.get("module"))` → `register` / `update` |
| `install_module`, `enable_module` | `install(names)` or `install(List.of(module))` |
| `uninstall_module`, `disable_module` | `uninstall(module)` |
| `upgrade_module` | `upgrade(module)` |
| `install_auto` | `installAuto()` |

---

## 6. Invariant Mapping and Known Boundaries

| `AGENTS.md` §3 Invariant | Corresponding Mechanism Here |
| :--- | :--- |
| 2. Generation isolation | §3: `setModuleDefs` publishes one generation; in-flight `Env` remains pinned |
| 4. Fail and roll back | §3: `manager.rollback(previous, previousDefs)` on compose or data failure |
| 6. Module boundaries | §1–§3: core provides mechanisms, business models arrive as `ModelDef` contributions; no direct `Store` writes from modules |
| 10. Module lifecycle | §3: atomic single-generation publish, reverse-dependency protection, rollback |
| 12. External identifier stability | §3: `data` xmlids registered at install, conditionally rewritten at upgrade, removed at uninstall |
| 15. ir.module* catalog consistency | §4: `onChange` projection, derived dependency/exclusion states, pending-state buttons, `button_immediate_*` bridge |

Boundaries retained from `AGENTS.md` §5: JSON-declared modules have no Java method bodies; uninstall does not cascade to user-created records or propagate `ondelete`; `ir.module*` is opt-in with IR, does not load `res.*` under `withIrModels`, approximates category hierarchy via `" / "` paths, and `button_immediate_*` does not execute Python or scan external module files.

Java model classes (static `_name` / `_inherit` declarations, R51) follow the same lifecycle: `AddonPackage.modelClasses(addon)` validates explicit declarations (`AddonCode.modelClasses()` plus `manifest.toml` `model_classes` loaded with `Class.forName` and the class-name pattern, rejecting duplicates and non-`Record` types) only for modules in the active order; `ModuleManager.defsFor` appends each compiled class as its own `ModelDef` contribution; validation errors fail before publication with unchanged `generation` and installed set; `ownedModels` includes `_name` model names but not extension targets, so uninstall removes the addon's layers and owned records while foreign model records survive. See `docs/DEVELOPER-MODEL-API.md` and `features/developer_model_api.feature`.

---

## 7. Code Index and Verification

| Topic | Key Files |
| :--- | :--- |
| Manifest and topology | `src/jodoo/core/module/ModuleManifest.java`, `ModuleGraph.java`, `ModuleSpec.java`, `ModuleInfo.java`, `ModuleState.java` |
| Lifecycle and adapters | `src/jodoo/core/module/ModuleManager.java`, `ModelClassCompiler.java`, `ModuleAdmin.java`, `ModuleMetaAdmin.java` |
| Catalog declarations and service | `src/jodoo/core/ir/IrModuleDefs.java`, `IrModuleService.java` |
| HTTP dispatch | `src/jodoo/core/RpcServer.java` |
| Behavioral verification | `test/jodoo/core/module/ModuleManagerTest.java`; `test/jodoo/core/ir/IrModuleTest.java`; `test/jodoo/core/bdd/ModulesBddTest.java`, `IrModuleBddTest.java`, `DeveloperModelApiBddTest.java`; `features/modules.feature`, `features/ir_module.feature`, `features/developer_model_api.feature` |

Verification entry point (required to pass after any production code change):

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh
```
