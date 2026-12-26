# Addon Incremental Model Extension (R43, first slice)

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

## 4. Example and verification

`addons/extension_demo/` is an `auto_install=false` example addon whose `ExtensionDemoCode` adds `res.partner.loyalty_level` and overrides the inherited `get_vat_label` method with `invokeSuper`. `features/addon_extension.feature` defines 3 Gherkin scenarios in 1:1 correspondence with `test/jodoo/core/bdd/AddonExtensionBddTest.java`, registered in `TestSuite.CLASSES`: additive field with ACL-bound reads/writes, method override with `invokeSuper`, and uninstall withdrawal with record survival. Full gate: `./run-tests.sh` → **948 Java / 139 JS PASS**.

## 5. Known boundaries

Declared model-level vs record-level method kinds (`@api.model` equivalent) are not implemented yet; `Call.ids` is empty for model-level calls only by convention, and dispatchers do not validate the kind. See `docs/ROADMAP.md` §R43.
