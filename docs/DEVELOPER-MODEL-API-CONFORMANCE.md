# Developer Model API Conformance Register — jodoo Implementation Alignment

`docs/DEVELOPER-MODEL-API.md` is the authoritative specification. This document records the jodoo implementation status, verified coverage, implementation gaps, phase progress and verification results against that specification. The specification itself records contract only.

**Current status:** All `JDM-*` requirements are implemented and verified. JDM Odoo ORM parity Phases 1 and 2 and the Phase 4 requirements `JDM-PARITY-FIELD-006` and `JDM-PARITY-ONCHANGE-001` are implemented and verified; Phase 3 (`JDM-PARITY-QRY-001/002/003`, `JDM-PARITY-FIELD-007`) and the remaining Phase 4 requirements (`JDM-PARITY-DECL-004/005`, `JDM-PARITY-SCHEMA-001`, `JDM-PARITY-COMPAT-001/002`) remain open.

## 1. Implemented baseline and components

### 1.1 Core baseline

| Mechanism | Location | Role |
| :--- | :--- | :--- |
| Declarative contribution | `src/jodoo/core/meta/ModelDef.java:20` (`define` `:56-57`, `extendFor` `:60`, `inherit` `:72-76`) | One module's fields, methods, inheritance and model flags |
| Field metadata | `src/jodoo/core/meta/FieldDef.java:11` (`of` `:100`, builder name validation `:244-248`) | One typed field definition and all Odoo field attributes |
| Composed model | `src/jodoo/core/meta/Model.java:9` (`invoke` `:52-64`, `methodLayers`, `methodKind`) | Immutable per-generation model with ordered method layers |
| Method layer | `src/jodoo/core/meta/Method.java:5`, `Call.java:12` (`invokeSuper` `:100-109`), `CallContext.java:14` | `self` recordset semantics and super-chain delegation |
| Immutable Registry | `src/jodoo/core/meta/Registry.java:130` (`compose`), `RegistryManager.java` | Atomic generation publication, inheritance composition, method-layer ordering |
| ORM runtime | `src/jodoo/core/orm/Env.java:40` (`read` `:617/:665`, `create` `:736`, `write` `:813`, `invoke` `:1490`, `of(CallContext)` `:1501`) | ACL, coercion, transactions, computes, constraints, CRUD base layers |
| Addon contribution | `src/jodoo/core/module/AddonCode.java:70` (`ModelSpec`), `:102` (`ExtensionSpec`), `:129` (`MethodSpec`) | Compiled addon compile-time declarations consumed by `ModuleManager` |
| Addon code loading | `src/jodoo/core/module/AddonPackage.java:475-499` (`code`, `Class.forName`, no-arg constructor) | Explicit class loading from `manifest.toml [code]` |
| Addon composition | `src/jodoo/core/module/ModuleManager.java:436-461` (`defsFor`), `:333-340` (`ownedModels`) | Emits `ModelDef` contributions in topological module order |
| CRUD overrides | `src/jodoo/core/orm/CrudMethods.java:40` (`BASE`), `MethodDispatcher.java` | Canonical CRUD args and base-layer fallback |

### 1.2 Implemented components

| Component | Status | Responsibility |
| :--- | :--- | :--- |
| `jodoo.core.orm.Record<T>` | Implemented | Developer base class: bound `Env` + recordset ids, typed `get`/`set`, typed relation accessors (`getMany2one`/`related`), iteration, `call`, `invokeSuper` |
| `jodoo.core.orm.ModelSet<T>` | Implemented | `env.of(Class)` facade: `browse`, `create`, `search` |
| `jodoo.core.orm.RecordAdapters` | Implemented | Reflective `MethodSpec` adapters for public instance/static model methods |
| `jodoo.core.model.Field<T>`, `jodoo.core.model.fields` | Implemented | Immutable field descriptors and factory methods |
| `jodoo.core.model.ModelAttributes`, `jodoo.core.model.SqlConstraint`, `jodoo.core.model.Constraint` | Implemented | Static `_name` resolver for runtime model-class lookup, `SqlConstraint` record for `_sql_constraints` metadata, and constraint annotation |
| `jodoo.core.model.ModelApiSchema` | Implemented | JSON-schema/API-document generation (`schema`, `json`) over composed Registry metadata and declaration metadata |
| `jodoo.core.meta.ModelIntrospector` declaration metadata projection | Implemented | Adds `annotations`, `immutable`, `rec_names_search` and `compute_method` to existing model/field metadata |
| `jodoo.core.module.ModelClassCompiler` | Implemented (internal) | Validates classes and compiles them to existing `ModelSpec` / `ExtensionSpec` / `MethodSpec` records |
| `Env.of(Class<T>)` | Implemented overload | Returns `ModelSet<T>` bound to the same `Env` |
| `AddonCode.modelClasses()` | Implemented default method | Ordered explicit list of model classes contributed by an addon |
| `manifest.toml` key `model_classes` | Implemented | Ordered class-name list for addons that do not implement `AddonCode` |
| `AddonPackage.modelClasses(addon)` | Implemented | Explicit class loading and validation for the two declaration sources |
| `ModuleManager.defsFor` integration | Implemented small extension | Appends compiled Java model-class contributions after existing addon contributions |

### 1.3 Pre-parity baseline

This baseline captures the implementation as it stood before parity Phases 1–2 and is kept as the gap reference; the Phase 1–2 additions are implemented in `ModelDef`/`FieldDef`/`Model`/`Registry`/`Env`/`ModelClassCompiler`/typed facades and documented in §2.13 and §3.4. Where this table and source differ, source is authoritative.

| Area | Implemented baseline | Evidence |
| :--- | :--- | :--- |
| Model declarations | Static class attributes `_name`, `_inherit`, `_inherits`, `_rec_name`, `_abstract`, `_transient`, `_transient_max_hours`, `_transient_max_count`, `_immutable`, `_rec_names_search`, `_description`, `_order`, `_parent_store`, `_log_access`, `_sql_constraints`; `@Constraint`; explicit discovery via `AddonCode.modelClasses()` / `manifest.toml model_classes`; projection to `AddonCode` records and `ModelDef` | `src/jodoo/core/model/ModelAttributes.java`, `SqlConstraint.java`, `Constraint.java`, `src/jodoo/core/module/ModelClassCompiler.java`, §1–§2 |
| Field descriptors | Immutable `Field<T>`; factories `Char`, `Text`, `Html`, `Integer`, `Float`, `Monetary`, `Boolean`, `Date`, `DateTime`, `Selection`, `Many2one`, `One2many`, `Many2many`, `Binary`, `Image`, `Json`, `Geometry`, `Reference`; modifiers `label`, `required`, `readonly`, `defaultValue`, `selectionLabel`, `compute`, `computeMethod`, `store`, `inverse` (o2m link field name), `digits`, `precision`, `currencyField`, `groups`, `companyDependent`, `translate`, `mask`, `protect`, `track`, `ondelete`, `srid`, `geometryType` | `src/jodoo/core/model/Field.java`, `fields.java`, `src/jodoo/core/meta/FieldDef.java` |
| Field types and attributes | `FieldType`: `CHAR`, `TEXT`, `HTML`, `INTEGER`, `FLOAT`, `MONETARY`, `BOOLEAN`, `DATE`, `DATETIME`, `SELECTION`, `BINARY`, `IMAGE`, `JSON`, `GEOMETRY`, `MANY2ONE`, `ONE2MANY`, `MANY2MANY`, `REFERENCE`; `FieldDef` had no `help`, `index`, `copy`, `domain`, `context`, `related`, `search`, `default` method, or computed-field inverse method; `OnDelete` had `RESTRICT`, `SET_NULL`, `CASCADE` only | `src/jodoo/core/meta/FieldType.java`, `FieldDef.java`, `OnDelete.java` |
| Model metadata | `ModelDef`: inherit chain, `abstractModel`, `immutable`, `transientModel` limits, `recName`, `recNamesSearch`, `_inherits` delegates, fields, methods, constraints, annotations; no `order`, `sqlConstraints`, `parentStore`, `logAccess`, or `description` | `src/jodoo/core/meta/ModelDef.java`, `Model.java` |
| Field compilation | `ModelClassCompiler.compileFields` scanned only `cls.getDeclaredFields()` static `Field` fields; fields declared on a non-model Java superclass were not inherited; extension declarations lacked model flags other than `_rec_name`/`_inherits` | `src/jodoo/core/module/ModelClassCompiler.java` (`compileFields`, `compileOne`), `src/jodoo/core/model/ModelAttributes.java` |
| Methods and dispatch | Public instance methods = `RECORD` layers; public static methods with leading `Env` = `MODEL` layers; methods from model Java parents (classes declaring static `_name`/`_inherit`) excluded, public methods from non-model Java superclasses included; parameter whitelist `String`, `boolean/Boolean`, `int/Integer`, `long/Long`, `double/Double`, `List`, `Map`, `Object`; overloads rejected; static CRUD declarations rejected; 3/4-parameter `name_search` arity tolerance; RPC `kwargs` were not forwarded to declared Java methods | `src/jodoo/core/orm/RecordAdapters.java`, `src/jodoo/core/module/ModelClassCompiler.java`, `src/jodoo/core/web/MethodDispatcher.java` fallback branch |
| CRUD override chain | Ten base methods (`create`, `write`, `unlink`, `read`, `search`, `search_count`, `search_read`, `read_group`, `name_get`, `name_search`) overridable via `UNDECLARED` layers; `invokeSuper`/`invokeBase`; typed `Record`/`ModelSet` route through overrides; `create` was single-map only; no batch create | `src/jodoo/core/orm/CrudMethods.java`, `Record.java`, `ModelSet.java` |
| Typed recordsets | `Record<T>`: `env`, `ids`, `id` (singleton guard), `count`, `isEmpty`, `get`, `getRaw`, `getMany2one`, `related`, `set`, `write`, `unlink`, `read`, `nameGet`, `setMany2one`, `setRelated`, `call`, `invokeSuper`, `iterator`; `ModelSet<T>`: `browse`, `create`, `search`/`searchCount` (`List`/`Query`), `read`, `write`, `unlink`, `nameGet`, `searchRead`, `readGroup`, `nameSearch`; untyped `RecordSet` additionally had `ensureOne`, `exists`, `filtered`, `filteredDomain`, `sorted`, `mapped`, `union`, `subtract`, `intersect`; no typed `copy`, `defaultGet`, `nameCreate`, `fieldsGet`, `onchange`, `fetch` | `src/jodoo/core/orm/Record.java`, `ModelSet.java`, `RecordSet.java` |
| Env runtime | Transactions/undo, ACL/context/user/sudo, required/constraint validation, expression and Java compute settlement, compute batching, `_inherits` delegation, ACL-aware reads/writes, active filter, `defaultGet`, `nameCreate`, `_parent_store` convention when `parent_path` is declared, multi-company consistency, transient `create_date`; no automatic `create_uid`/`write_uid`/`create_date`/`write_date`, no unique constraints, no x2many commands | `src/jodoo/core/orm/Env.java`, `src/jodoo/core/meta/Registry.java`, `docs/ORM-SEMANTICS.md` |
| Domain and query | `Query` supports domain, order, offset, limit, `active_test`; `Domain` supports `=`, `==`, `!=`, `<>`, `>`, `>=`, `<`, `<=`, `in`, `not in`, `like`, `not like`, `ilike`, `not ilike`, `=?`, `=ilike`, `child_of`, `parent_of`, `geo_*`; `=ilike` shares an internal match kind with `=?`; no `=like`/`not =like`, no `any`/`not any`; dot paths capped at 3 hops; `ReadGroup` supports `__count`, `__domain`, and `count/sum/avg/min/max` aggregates, no date/time granularity or `__range` | `src/jodoo/core/orm/Query.java`, `src/jodoo/core/expr/Domain.java`, `src/jodoo/core/orm/ReadGroup.java` |
| Onchange | `jodoo.core.web.OnchangeService` evaluates an `onchange` method layer if declared, otherwise dependent computed fields over a read-only overlay store; no typed API, no Java `@Onchange` | `src/jodoo/core/web/OnchangeService.java`, `WebClientProtocol.java` |
| Schema | `ModelApiSchema.schema(Registry)`, `schema(Registry, model)`, `json(...)`; `jdm_model_schema` RPC method; `json_schema_dialect` at document level, `$schema` inside `json_schema`; no parity metadata yet | `src/jodoo/core/model/ModelApiSchema.java`, §2.12 |

## 2. Requirement gaps and coverage

### 2.1 Pre-parity requirement gaps

This table preserves the pre-parity "current gap" notes from the requirement register; the normative requirements live in `docs/DEVELOPER-MODEL-API.md` §9.4.

| ID | Pre-parity gap |
| :--- | :--- |
| `JDM-PARITY-DECL-001` | `compileFields` scans only `cls.getDeclaredFields()` |
| `JDM-PARITY-DECL-002` | Extension declarations expose only `_inherit`, `_inherits`, `_rec_name` |
| `JDM-PARITY-DECL-003` | `ModelDef` has no default order; `Query.select` sorts by id when no order is given |
| `JDM-PARITY-DECL-004` | Only transient `create_date` is populated; no `logAccess` flag or audit-field maintenance |
| `JDM-PARITY-DECL-005` | No model-level declarative unique constraints; `ModelDef` has only field-constraint methods |
| `JDM-PARITY-DECL-006` | Runtime infers parent-store behavior only when a model declares `parent_path` plus self-referential `parent_id`; no model flag |
| `JDM-PARITY-DECL-007` | `ModelDef` had no description |
| `JDM-PARITY-FIELD-001` | No related descriptor or runtime dependency derivation |
| `JDM-PARITY-FIELD-002` | `FieldDef` has none of these attributes |
| `JDM-PARITY-FIELD-003` | `Date`/`DateTime` are plain `String`; no `Priority`/`Properties` factories; no typed temporal/reference accessors |
| `JDM-PARITY-FIELD-004` | No `Command` type and no command execution in `Env`; x2many writes replace id lists only |
| `JDM-PARITY-FIELD-005` | `OnDelete` has only `RESTRICT`, `SET_NULL`, `CASCADE` |
| `JDM-PARITY-FIELD-006` | Implemented: `Field.inverseMethod(String)`/`FieldDef.inverseMethod`, compile/activation validation, transactional write-back with re-entry guard and rollback, metadata/codec projection |
| `JDM-PARITY-FIELD-007` | No `search` field method; `fields_get` marks non-stored fields non-searchable |
| `JDM-PARITY-FIELD-008` | `Field.defaultValue(T)` stores only a constant |
| `JDM-PARITY-RS-001` | Untyped `RecordSet` has these; typed `Record<T>`/`ModelSet<T>` do not |
| `JDM-PARITY-RS-002` | No `copy` on `Env`, `Record`, or `ModelSet` |
| `JDM-PARITY-RS-003` | `Env.defaultGet`/`Env.nameCreate` and `ModelIntrospector.fieldsGet` exist, but no typed facade entry points |
| `JDM-PARITY-RS-004` | `Env.create` and `ModelSet.create` accept one map; RPC `create` accepts one map; no batch override |
| `JDM-PARITY-RS-005` | `id()` enforces singleton, but `get` reads the first record silently and new collection operations are absent |
| `JDM-PARITY-RS-006` | No typed fetch/searchFetch; only `Env.prefetch` and `searchRead` maps |
| `JDM-PARITY-METH-001` | Whitelist is limited; RPC `kwargs` are dropped for declared Java methods; no typed record parameters or `@Kwargs` |
| `JDM-PARITY-METH-002` | Only the ten CRUD base methods have canonical override dispatch; typed facades for the other methods do not exist |
| `JDM-PARITY-QRY-001` | `Domain` lacks `=like` and `any`/`not any`; `=ilike` shares internal kind with `=?`; no semantics matrix |
| `JDM-PARITY-QRY-002` | `ReadGroup` supports scalar group-by and `count/sum/avg/min/max` only; no granularity, `__range`, or timezone handling |
| `JDM-PARITY-QRY-003` | `Domain` hard-caps dot paths at 3 hops; nested relation traversal coverage is limited |
| `JDM-PARITY-ONCHANGE-001` | Implemented: `jodoo.core.orm.OnchangeService` core with web shell delegation, typed `ModelSet.onchange`, `@Onchange` staged overlay with deterministic ordering and legacy `onchange` base composition |
| `JDM-PARITY-SCHEMA-001` | `ModelApiSchema`/`ModelIntrospector` lack parity metadata and capability flags |
| `JDM-PARITY-COMPAT-001` | New semantics could alter existing model behavior |
| `JDM-PARITY-COMPAT-002` | Multi-phase implementation could add parallel machinery |

### 2.2 Parity phase implementation status

**Implementation status:** Phase 1 and Phase 2 are implemented and verified, and Phase 4 is partially implemented and verified for `JDM-PARITY-FIELD-006` (computed-field `inverseMethod`) and `JDM-PARITY-ONCHANGE-001` (ORM onchange core, typed `ModelSet.onchange`, `@Onchange`) (`JDM-PARITY-*` scenarios in `features/developer_model_api_parity.feature` map 1:1 to `DeveloperModelApiParityBddTest.java`; full `./run-tests.sh` PASS). Phase 3 and the remaining Phase 4 requirements (`JDM-PARITY-DECL-004/005`, `JDM-PARITY-SCHEMA-001`, `JDM-PARITY-COMPAT-001/002`) remain open and MUST NOT be treated as delivered.

Normative phase mapping is in `docs/DEVELOPER-MODEL-API.md` §9.5.

**Dependencies:** Phase 1 items are independent of each other except `JDM-PARITY-FIELD-002` (`copy` flag) before `JDM-PARITY-RS-002`; Phase 2 `JDM-PARITY-RS-002` depends on `JDM-PARITY-FIELD-002`; Phase 2 `JDM-PARITY-METH-002` includes Phase 2's new entry points and the `onchange` layer delivered with Phase 4 `JDM-PARITY-ONCHANGE-001`; Phase 3 `JDM-PARITY-FIELD-007` depends on `JDM-PARITY-METH-002` for search-method layers; Phase 4 `JDM-PARITY-DECL-004`/`JDM-PARITY-DECL-005` must be covered by Phase 2 batch-create tests before closure. Phases MAY be delivered as multiple additive PRs; each requirement MUST NOT be marked complete until its scenarios and tests exist.

## 3. Verification record

1. Implemented `features/developer_model_api.feature` with 31 Gherkin scenarios mapping one-to-one to the 31 `JDM-*` requirements, and `test/jodoo/core/bdd/DeveloperModelApiBddTest.java` (31 test cases) registered in `TestSuite.CLASSES`.
2. Implemented a test fixture addon under `test/fixtures/addons/model_api_demo/` with a `manifest.toml` `model_classes` list, static `_name`/`_inherit` model classes, prototype inheritance, mixin, `_inherits` delegation (`DemoLead`), constraint examples, Java compute methods (`DemoOrder._compute_total`, void `_compute_summary`/`_compute_summary_live` with a batch call counter), inherited parent compute methods (`DemoParentOrder` extending public non-model `ParentComputeBase` and `DemoPackageParentOrder` extending package-private `PackageParentComputeBase`), model-class CRUD overrides (`DemoNote`, whose read override calls typed getters; `DemoNameThree` with a three-parameter `name_search` override), typed relations (`partner_id`, `line_ids`, `tag_ids`) and model flags (`DemoAppendOnly` immutable/recNamesSearch, `DemoWizard` transient limits), plus additional fixture addons `model_api_ext` (multi-addon top layer), `model_api_partner_ext` (extension of existing `res.partner`), `model_api_crud_demo` (CRUD overrides via `AddonCode`), `model_api_code_demo` (`AddonCode.modelClasses()` discovery) and `model_api_bad` (deliberately invalid class for activation rollback).
3. Covered: static-declaration-to-IR mapping, field descriptor mapping and invalid names, method kind detection and RPC parity, model-class constraints and rollback, `_inherits` delegation through proxy fields, typed recordset CRUD and iteration, `invokeSuper` through layers and direct-call boundary, Java compute methods (stored flush, non-stored read, void batch self-assignment, multi-level chains and extension compute overrides), typed relation accessors and existence validation plus typed relation write helpers, all ten model-class CRUD overrides through `Record`/`ModelSet` accessors (including `searchRead`/`readGroup`/`nameSearch`), pass-through fallbacks on models without overrides, three- and four-parameter `name_search` overrides and stacked extension layers, CRUD signature (arity/parameter/return type) validation, read-override re-entrancy and `getRaw`, inherited parent compute methods from public and package-private non-model superclasses, non-stored void compute batching, static model flags and vacuum/immutability/name_search behavior, schema generation (`json_schema_dialect`, `json_schema`, `annotation_sources`) over Java/RPC with the removed admin JDM page route and `jdm_schema` action rejected, generation pinning and uninstall, explicit discovery (no `modelClasses`/manifest entries means no models), and compatibility with existing `AddonCode` / dynamic models.
4. Full gate: `./run-tests.sh` passes (all Java suites and JS tests).
5. Parity Phases 1–2: `features/developer_model_api_parity.feature` scenarios map 1:1 to `DeveloperModelApiParityBddTest.java` (registered in `TestSuite.CLASSES`); fixture addons `test/fixtures/addons/model_api_parity/`, `model_api_parity_ext/`, `model_api_parity_conflict/` and `model_api_parity_bad/` cover valid declarations, additive extension, conflict rollback (unchanged generation) and invalid order activation failure; full `./run-tests.sh` PASS.
6. Parity Phase 4 slice (`JDM-PARITY-FIELD-006`, `JDM-PARITY-ONCHANGE-001`): `features/developer_model_api_parity.feature` adds the inverse write-back and onchange scenarios with 1:1 cases in `DeveloperModelApiParityBddTest.java` and fixtures `ParityInverse`, `ParityOnchangeTyped`, `ParityOnchangeLayer` and `ParityOnchangeTypedExt`; coverage includes inverse validation/rollback/re-entry/ACL/metadata/codec round-trip, deterministic `@Onchange` staging and layered `invokeSuper`, legacy onchange composition, ACL input/output filtering, no persistence/automation side effects, generation pinning and parity of the ORM core with the web shell; full `./run-tests.sh` PASS.
7. `JDM-COMPUTE-002` (`@depends`): `features/developer_model_api.feature` adds scenario `JDM-COMPUTE-002` mapped 1:1 to `DeveloperModelApiBddTest.dependsAnnotationDeclaresComputeDependencies`, with fixtures `DemoDepends` (`model_api_demo`) and `ComputeDependsExt` (`model_api_compute_ext`); coverage includes annotation metadata/triggers/rank, stored and non-stored and void computes, dotted cross-model recompute, extension override merging and invalid/unbound/unknown/self/cyclic declaration failures; full `./run-tests.sh` PASS.
8. `JDM-API-003` (static `_inherit`/`_inherits`): `features/developer_model_api.feature` adds scenario `JDM-API-003` mapped 1:1 to `DeveloperModelApiBddTest.modelClassStaticInheritAndInheritsAttributes`, with fixture addons `test/fixtures/addons/model_api_attr/` (`AttrChild` with `String[] _inherit` and mixin, `AttrLead` with `Map _inherits`) and `model_api_attr_ext/` (`AttrChildExt` pure `_inherit` extension, `AttrChildModelExt` `_name` + self `_inherit` extension); coverage includes prototype parents, mixins, extensions, delegate proxy read/write, cross-addon layers and uninstall withdrawal, plus compile failures for missing declarations, non-static, null, wrong-typed, empty, invalid, duplicate and conflicting declarations; full `./run-tests.sh` PASS.

## 4. Phased implementation plan and status

### 9.7 Phased implementation plan

Each phase follows the repository TDD/BDD loop: scenarios first in `features/developer_model_api_parity.feature` (1:1 with requirement IDs before implementation) plus targeted unit/domain tests, then implementation, then full `./run-tests.sh` PASS. New fixture classes belong in a dedicated test fixture addon (e.g., `test/fixtures/addons/model_api_parity/`) registered through `manifest.toml model_classes`; fixtures for a phase MAY extend existing `model_api_*` fixture addons when that keeps coverage localized. No parity requirement may be documented as implemented until its phase exit gate passes.

#### Phase 1 — Declaration and descriptor parity (implemented and verified)

- **Scope**: `JDM-PARITY-DECL-001`, `-002`, `-003`, `-006`, `-007`; `JDM-PARITY-FIELD-002`, `-003`, `-005`, `-008`.
- **Implementation slices**:
  1. Extend `ModelDef`/`Model` and `FieldDef`/`Field` additively with the metadata attributes in scope; keep all existing builders/constructors/source compatibility.
  2. Extend `ModelClassCompiler` and `ModelClassCompiler.compileFields` to walk non-model Java superclasses base-first, validate duplicates, compile extension attributes, and validate `SqlConstraint` metadata only if landed (actual constraint enforcement is Phase 4).
  3. Implement default ordering through the existing `Query`/`Env` selection paths and ensure pushdown/equivalence coverage.
  4. Implement `parentStore` flag validation on top of the existing `Env` parent-path maintenance.
  5. Implement field metadata/modifiers, typed temporal/reference/priority/properties helpers, `OnDelete.SET_DEFAULT`, and callable default methods through existing `Env.defaultGet`/create paths.
- **Exit criteria**: activation-time validation rejects all malformed declarations with unchanged `generation`; default order matches Memory/JDBC; `SET_DEFAULT` and callable defaults work through create/write/rollback; typed date/time helpers round-trip; all Phase 1 scenarios pass; full `./run-tests.sh` PASS.
- **Implementation status**: Implemented and verified. Implemented in `ModelDef`/`Model`, `FieldDef`/`Field`/`fields`/`OnDelete`/`ReferenceValue`, `ModelClassCompiler`, `Registry`, `Env`, `ModelIntrospector`/`ModelApiSchema`; fixture addons `model_api_parity` and `model_api_parity_bad`; 9 Phase 1 scenarios in `features/developer_model_api_parity.feature` / `DeveloperModelApiParityBddTest.java`; full `./run-tests.sh` PASS.

#### Phase 2 — Typed recordset, CRUD, x2many and method adaptation (implemented and verified)

- **Scope**: `JDM-PARITY-RS-001`..`-006`; `JDM-PARITY-FIELD-001`, `-004`; `JDM-PARITY-METH-001`, `-002`.
- **Implementation slices**:
  1. Add typed collection/algebra methods to `Record`/`ModelSet` reusing `RecordSet`/`Query`/`Env` semantics, preserving Env/model/class identity and read-override rules.
  2. Add `Env.copy`/`Record.copy` with `Field.copy` semantics; add typed `defaultGet`/`nameCreate`/`fieldsGet`; add `fetch`/`searchFetch` if scheduled.
  3. Add `createMulti`/`create_multi` and list-shaped RPC `create` with atomic rollback and single-override per-item compatibility.
  4. Add `Command` value type and execute all command codes in `Env` for create/write/x2many relations, including inverse synchronization, ondelete, computes and ACL.
  5. Implement `related` fields in the descriptor/compile/expression path with dependency derivation and stored recomputation.
  6. Extend `RecordAdapters` and `MethodDispatcher` for typed record parameters, JSON/null/numeric coercion, `@Kwargs` and `callKw`; extend canonical override chain and typed facades for `copy`, `default_get`, `name_create`, `fields_get`, batch create (with `onchange` delivered in Phase 4).
- **Exit criteria**: all new typed APIs route through overrides and `invokeSuper`; batch create and x2many command rollback tests pass; `copy` respects `copy=false`/relations/defaults; kwargs forwarding and rejection behave as specified; all Phase 2 scenarios pass; full `./run-tests.sh` PASS.
- **Implementation status**: Implemented and verified. Implemented in `Command`, `Record`, `ModelSet`, `Env` (`copy`, `createMulti`, `defaultGet`, `nameCreate`, x2many command execution, `SET_DEFAULT`, proxy change triggers), `CrudMethods` (canonical `copy`/`default_get`/`name_create`/`fields_get`/`create_multi` layers and aliases), `RecordAdapters` (typed record/model-set parameters, `@Kwargs`, numeric/null coercion), `MethodDispatcher`/`RpcServer` (list-shaped `create`, kwargs forwarding/rejection), fixture addons `model_api_parity`/`model_api_parity_ext`/`model_api_parity_conflict`; 10 Phase 2 scenarios in `features/developer_model_api_parity.feature` / `DeveloperModelApiParityBddTest.java`; full `./run-tests.sh` PASS.

#### Phase 3 — Query, domain and grouping parity (not started)

- **Scope**: `JDM-PARITY-QRY-001`..`-003`; `JDM-PARITY-FIELD-007`.
- **Implementation slices**:
  1. Implement complete domain operator semantics and a shared operator conformance matrix; fix `=ilike` modeling if it diverges from Odoo; add `=like`/`not =like` and nested `any`/`not any`.
  2. Extend `ReadGroup` with date/time granularity, `__range`, timezone handling, and exact Memory/JDBC equivalence including existing aggregates.
  3. Generalize dotted-path traversal and validation with bounded cycle-safe evaluation and pushdown equivalence.
  4. Implement `Field.searchMethod` and exact domain behavior on non-stored computed/related fields; align `fields_get` capability flags.
- **Exit criteria**: a single operator/path/granularity matrix passes identically on `MemoryStore` and `JdbcStore`; SQL injection-safe parameterization remains intact (existing `SqlInjectionBddTest` stays green); depth/cycle limits fail explicitly; all Phase 3 scenarios pass; full `./run-tests.sh` PASS.
- **Implementation status**: Not started. Requirements remain specification-only; no Phase 3 row is implemented or verified.

#### Phase 4 — Transactional behavior, onchange and schema closure (partially implemented)

- **Scope**: `JDM-PARITY-DECL-004`, `-005`; `JDM-PARITY-FIELD-006`; `JDM-PARITY-ONCHANGE-001`; `JDM-PARITY-SCHEMA-001`; `JDM-PARITY-COMPAT-001`, `-002`.
- **Delivered slice**: `JDM-PARITY-FIELD-006` and `JDM-PARITY-ONCHANGE-001` are implemented and verified.
- **Implementation slices**:
  1. Implement opt-in audit fields/log access with create/write stamping, readonly enforcement, schema/introspection, and compatibility default behavior.
  2. Implement declarative unique constraints validation/enforcement with transaction rollback and JDBC concurrency safety; expose constraints in metadata/schema.
  3. Implement computed-field `inverseMethod` write-back with re-entry protection and rollback.
  4. Move/refactor onchange evaluation core into the ORM-accessible layer, preserve web payloads, add typed `onchange` and `@Onchange` staged-overlay methods with deterministic layer composition and no persistence/automation side effects.
  5. Complete `ModelIntrospector`/`ModelApiSchema` coverage for all new metadata; verify no admin route/action regression.
  6. Run full compatibility/invariant audit: existing JDM and ORM tests, generation pinning/uninstall/rollback, ACL/sudo, pure-JDK/package dependency check, no codegen/method-body serialization; update `docs/DEVELOPER-MODEL-API.md` §2.13/§3.4 and the status tables in this register only after verification.
- **Exit criteria**: audit fields, unique constraints (including concurrent JDBC duplicate rejection), inverse write-back, and onchange all pass positive/negative/rollback/ACL tests with unchanged `generation` on failure; schema reflects every parity metadata item; all parity scenarios pass; full `./run-tests.sh` PASS; documentation status updated with evidence.
- **Implementation status**: Partially implemented and verified. Delivered: `JDM-PARITY-FIELD-006` (in `Field`/`FieldDef`/`Registry`/`Env.write` inverse dispatch with re-entry guard and rollback, metadata and `DeclarativeModelDefCodec` support, compile/activation validation) and `JDM-PARITY-ONCHANGE-001` (ORM `jodoo.core.orm.OnchangeService` core with web shell delegation, typed `ModelSet.onchange`, `@Onchange` annotation and staged overlay compilation/composition, deterministic order, legacy `onchange` base composition and ACL filtering). Still open: `JDM-PARITY-DECL-004` audit stamping, `JDM-PARITY-DECL-005` declarative unique constraint enforcement/JDBC concurrency, `JDM-PARITY-SCHEMA-001` schema closure and `JDM-PARITY-COMPAT-001/002` closure audit. Phase 1/2 metadata preparation exists for the open items: `SqlConstraint` compiles and validates declarative unique metadata (no enforcement yet), and static `_log_access` declares audit flags as metadata without changing default audit behavior.

## 5. Verification strategy and acceptance gates

1. **Scenario-first coverage**: `features/developer_model_api_parity.feature` MUST contain at least one scenario per `JDM-PARITY-*` ID, written before implementation; `test/jodoo/core/bdd/DeveloperModelApiParityBddTest.java` MUST map 1:1 and be registered in `test/jodoo/core/test/TestSuite.java`. Existing `features/developer_model_api.feature`/`DeveloperModelApiBddTest.java` MUST remain green unchanged.
2. **Mandatory test dimensions per requirement** where applicable: normal path, boundary/empty/multi-record/null cases, hostile/malformed input, failure/rollback (including generation unchanged and no partial writes), ACL/sudo behavior, generation pinning/uninstall, compute/constraint interaction, Memory vs JDBC equivalence, and RPC/webclient shape compatibility. Unit-level tests supplement domain areas through existing test files (e.g., `test/jodoo/core/test/ExprDomainTest.java`, `StoreCrudTest.java`, `ComputeConstraintTest.java`, `InheritanceTest.java`, `MetadataTest.java`).
3. **Fixtures**: new fixture addons under `test/fixtures/addons/model_api_parity/` (explicit `manifest.toml model_classes` or `AddonCode.modelClasses()`) MUST cover valid declarations and deliberately invalid classes for activation rollback. Test fixtures are the only place for business models (invariant: core stays business-model free).
4. **No false completion**: a phase is complete only when its scenarios and TDD tests pass, `./run-tests.sh` passes without regression, and any changed default is documented or preference-gated (`JDM-PARITY-COMPAT-001`). Until then this register's phase and coverage status stays "specification only" for unimplemented items, and `docs/DEVELOPER-MODEL-API.md` §2.13/§3.4 must not claim parity capabilities before verification.
5. **Documentation sync**: implementation updates must update §2.13/§3.4 (implemented surface and boundaries), the requirement/phase status in this register, and `docs/README.md` if new mechanisms warrant explanation; they must not add commit hashes or state counters unrelated to behavior.

## 6. Implementation notes and resolved decisions

### 6.1 Resolved during implementation

7. **`JDM-PARITY-FIELD-001` stored related fields**: stored related uses the existing expression-compute metadata path, not a second evaluator. `FieldDef.related` contributes to `depends`, `isComputed()` includes `related`, and `Env.evaluateCompute` evaluates `Values.path`; existing trigger/rank/flush settlement recomputes stored values, proxy-edge propagation notifies child computes when delegate fields change, and `Env.queueTriggers` expands link-field changes to proxy fields backed by that link. Non-stored related evaluates on demand; related defaults to readonly unless explicitly `.readonly(false)`; malformed paths, compute/related conflicts, missing first-hop fields/comodels and cyclic related fields fail at compile/activation before publication.
8. **`JDM-PARITY-RS-006` fetch APIs**: `Record.fetch(String...)` and `ModelSet.searchFetch(domain|Query, String... fields)` are implemented in Phase 2. They route through the existing `read`/search paths (including read overrides), preserve pinned Env/ACL/compute semantics, and add no second cache; empty recordsets do not trigger a read.
9. **`JDM-PARITY-METH-001` typed recordset parameters over RPC**: a typed `Record<C>` parameter accepts a single JSON integer id, a JSON list of integer ids, or an in-process `Record` bound to the same Env/model/class. A typed `ModelSet<C>` parameter accepts `null`, a same-Env `ModelSet` of the same model/class, or a same-Env typed `Record`; bare integer/list arguments for `ModelSet` are rejected with an explicit `IllegalArgumentException`. Wrong Env/model/class arguments fail explicitly. Optional/named arguments use a trailing `@Kwargs Map<String,Object>` parameter and `callKw`; RPC `kwargs` are forwarded, never silently dropped, and rejected when the called method declares no `@Kwargs`.
10. **`fields_get` and canonical layer entries**: `Env.fieldsGet` adds only field visibility filtering (no extra model ACL check), while CRUD `fields_get` overrides enter through `CrudMethods` and delegate via `invokeSuper`; `ModelIntrospector`/`ModelApiSchema` project the new Phase 1–2 metadata (`description`, `order`, `parent_store`, `log_access`, `sql_constraints`, `kwargs_methods`, field `help`/`index`/`copy`/`domain`/`context`/`related`/`default_method`). `CrudMethods.CANONICAL` includes `copy`, `default_get`, `name_create`, `fields_get`, `create_multi` and `onchange`; Java aliases include `copyRecord`, `defaultGet`, `nameCreate`, `fieldsGet`, `createMulti`, `searchCount`, `searchRead`, `readGroup`, `nameGet`, `nameSearch`. RPC `create` accepts either one map or a list of maps, with the list shape entering the `create_multi` layer.
11. **Declarative SQL constraints in Phases 1–2**: `SqlConstraint`/static `_sql_constraints` and `ModelDef.Builder.sqlConstraint` compile and validate name/uniqueness/stored-scalar metadata and are exposed in metadata/schema only; enforcement, rollback and JDBC uniqueness concurrency remain Phase 4 work and must not be assumed available.
12. **Validation and runtime hardening from implementation**: `Registry.compose` validates declarations (including related paths) before building triggers/rank so missing first-hop/comodel errors surface explicitly; `MetaModelDefs` ondelete selection includes `set_default` so meta-model sync accepts `SET_DEFAULT`; empty many2many reads return an empty list instead of recursively scanning the inverse; singleton value accessors (`getDate`/`getInstant`/`getReference`) throw `IllegalStateException` naming the count for both empty and multi-record sets while legacy `get`/`getRaw`/`set` keep their documented compatibility behavior.
13. **Implemented Phase 4 slice (`FIELD-006`, `ONCHANGE-001`)**: `inverseMethod` metadata is additive (`inverse_method`), `Field.inverse(String)` keeps o2m semantics, inverse methods require public instance single-parameter (`Object` or field-compatible) `void` methods validated at compile/activation, and `Env.write` invokes them inside the existing transaction/undo boundary with per-record recursive write rejection and full rollback on failure. Onchange evaluation keeps legacy web payloads by moving the core into `jodoo.core.orm.OnchangeService` (web shell delegates), exposes `ModelSet.onchange(values, fieldName)`, validates `@Onchange` declarations/triggers before publication, runs triggered methods in deterministic method-map order on a target-row-only writable overlay, refreshes dependent expression/`computeMethod` computes, and composes legacy `onchange` layers with the staged base through `CrudMethods.invokeBase`.

### 6.2 Open questions

These questions remain open and must be resolved before the owning phase is implemented.

1. **`JDM-PARITY-DECL-004` audit field visibility**: whether `logAccess` is opt-in per model, via a global preference, or both; default MUST preserve existing behavior. Owning phase: Phase 4.
2. **`JDM-PARITY-DECL-005` JDBC concurrency mechanism**: whether uniqueness is enforced by a JDBC unique index/constraint generated from metadata or by a store-level transactional uniqueness index; must hold across processes and remain rollback-safe. Owning phase: Phase 4.
