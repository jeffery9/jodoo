# Addon Incremental Model Extension and Method Kinds (R43)

R43 lets compiled addon Java code extend a model owned by the core or another addon, the way Odoo `_inherit` does. No generated model classes, no runtime source compilation and no new registry mechanism are introduced: the delta is an ordinary `ModelDef` extension published through the existing `ModuleManager` / `RegistryManager` lifecycle, composed by `Registry` and withdrawn on uninstall.

## 1. Declaration

`AddonCode.extensions()` returns `AddonCode.ExtensionSpec` records:

| Member | Meaning |
| :--- | :--- |
| `inherit` | Target model name, validated against the model-name pattern |
| `recName` | Optional `_rec_name` override, validated against the method-name pattern |
| `fields` | Additive `FieldDef` list; duplicates within one spec are rejected |
| `constraints` | Additive `Constraint` list (watched fields plus method name) |

`AddonPackage.codeExtensions(addon)` resolves the specs of one package's compiled `AddonCode` classes. `ModuleManager.defsFor(order)` emits one `ModelDef.extendFor(addon, inherit)` per spec, in install order, before the package's `MethodSpec` method layers, so extension fields are composed first and method layers stay outermost. Hostile declarations (bad inherit, bad field name, duplicate field, bad constraint method) fail in the record's compact constructor before any generation is published.

## 2. Composition and ACL

`RegistryManager.setModuleDefs(defs, handlers, ai)` publishes the module defs together with `baseDefs` and `dynamicDefs` as one atomic generation. `Registry.compose` resolves an extension with `resolveExtension`, which merges the parent model's `Effective` contribution then the delta's contribution; `apply` adds fields through `mergeField`, appends method layers and constraints, and records module attribution in `Model.mods`. Conflicting field types are rejected. Existing `Env` instances stay pinned to their prior generation (invariant 10).

The added field is an ordinary `Env`-backed field: `create`, `write`, `read`, computes, constraints, field groups and record rules apply unchanged, so a restricted caller receives `AccessError` and no `sudo()` is implied (invariant 22). `MethodSpec` layers on the inherited model are already outermost and can delegate with `Call.invokeSuper`; `Model.methodChain(name)` exposes the base-to-top module order.

## 3. Uninstall

`ModuleManager.uninstall(name)` publishes `defsFor(nextOrder)` without the addon's deltas. `ownedModels(name)` includes only whole models declared by the addon (`ModelSpec` / catalog `models`), never an `ExtensionSpec.inherit` target, so uninstall withdraws the field, the method layer, the constraint and the module attribution while records of the foreign model survive. A fresh generation is published and rollback restores the previous generation on failure.

## 4. Declared method kinds

`MethodKind` (`UNDECLARED`, `MODEL`, `RECORD`) is the metadata equivalent of Odoo's `@api.model` distinction; Java method bodies are never serialized (invariant 11). `AddonCode.MethodSpec` gained a fourth `kind` member (the three-argument constructor stays `UNDECLARED` for legacy layers), and a declared kind on a base CRUD override is rejected because `CrudMethods` owns that dispatch. `ModelDef.methodKinds` carries only the enum, `Registry.LayerContribution` transports it to `Model.Layer`, `Model.methodKind(name)` exposes the outermost layer, and `Call.kind()` / `Call.invokeSuper` preserve it down the chain.

`Model.invoke` normalizes a `MODEL` method to an empty recordset, rejects an empty recordset for a `RECORD` method, and forbids `Call.get` / `Call.read` (`self` fields) on `MODEL` layers. `RpcServer.dispatch`, `WebClientProtocol.dispatch` and `AddonRouter.dispatch` read the declared kind: a model method consumes no id list (all arguments are method arguments) and can be called with `args: []`, while a record method keeps the Odoo `args[0] = ids` / path-parameter contract. ACL, field groups and record rules apply unchanged (invariant 22).

## 5. Example and verification

The R43 fixture lives at `test/fixtures/addons/extension_demo/` and is not a shipped addon under `addons/`. Its `ExtensionDemoCode` adds `res.partner.loyalty_level`, overrides the inherited `get_vat_label` method with `invokeSuper` and declares one `MODEL` and two `RECORD` methods; `controllers/extension_controllers.json` supplies the declarative routes for controller dispatch. `run-tests.sh` copies `test/fixtures/addons/` into the test classpath under `out/addons` before running tests, while `run-server.sh` and production packaging omit it. `features/addon_extension.feature` defines 4 Gherkin scenarios in 1:1 correspondence with `test/jodoo/core/bdd/AddonExtensionBddTest.java`, registered in `TestSuite.CLASSES`: additive field with ACL-bound reads/writes, method override with `invokeSuper`, uninstall withdrawal with record survival, and declared kind dispatch across `Env`, JSON-RPC, webclient protocol and controller routes. Full gate: `./run-tests.sh` → **1076 Java / 186 JS PASS**.

## 6. Known boundaries

`UNDECLARED` layers keep their permissive legacy dispatch so existing addons and CRUD overrides are unaffected; only explicitly declared kinds are validated. Method kinds are per-layer metadata: the outermost layer's kind governs dispatch, and mixing different declared kinds across layers of one method is not rejected during composition. See `docs/ROADMAP.md` §R43.

## 7. Static-attribute declaration (`_name` / `_inherit`, R51)

R51 adds a typed Java developer surface over the same extension mechanism: a model class declaring static `_name` and `_inherit`/`_inherits` plus static flags (`_rec_name`, `_abstract`, `_transient`, `_transient_max_hours`, `_transient_max_count`, `_immutable`, `_rec_names_search`, `_description`, `_order`, `_parent_store`, `_log_access`, `_sql_constraints`) compiles to `AddonCode.ModelSpec` plus `ModelDef` flags, while a class declaring static `_inherit` without its own `_name` compiles to `AddonCode.ExtensionSpec` plus method layers on the target, without owning the target model; public instance methods annotated `@Constraint` additionally register `ModelDef` constraints enforced by `Env.flush`, static `_inherits` `Map<String,String>` entries compile to `ModelDef` `_inherits` delegation links, `Field.computeMethod` fields evaluate value-returning or void Java compute methods in batch flush/read with extension overrides, public instance `CrudMethods.BASE` methods compile as CRUD override layers with arity/parameter/return-type validation and typed `Record`/`ModelSet` accessors (including `searchRead`/`readGroup`/`nameSearch` and `getRaw`) route through them with read-override re-entrancy protection, typed relation accessors validate existence and typed write helpers enforce comodel/`Env` identity, and `ModelApiSchema` / `ModelIntrospector` expose `json_schema_dialect`/`json_schema` payload schemas and per-source `annotation_sources`. Classes are discovered only explicitly through `AddonCode.modelClasses()` or the manifest `model_classes` list; `ModelClassCompiler` validates them before publication, emits each class as its own `ModelDef` contribution in declaration order, and leaves `Registry.compose`, `Call.invokeSuper`, `ownedModels`, generation pinning and uninstall withdrawal unchanged. `features/developer_model_api.feature` + `DeveloperModelApiBddTest.java` cover `_inherit` on `res.partner`, inherited parent compute methods, extension composition and multi-addon layer ordering with fixture addons `model_api_demo`, `model_api_ext` and `model_api_partner_ext`; full gate `./run-tests.sh` PASS. See `docs/DEVELOPER-MODEL-API.md`.
