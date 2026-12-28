# Jodoo Developer Model API — Architecture & Specification

**Status:** Written — implemented and extended. All 31 `JDM-*` requirements (including static Odoo-style model-class attributes `_name`/`_inherit`/`_inherits` `JDM-API-003`, model-class constraints `JDM-CONSTRAINT-001`, `_inherits` delegation `JDM-INHERITS-001`, Java compute methods `JDM-COMPUTE-001`, `@depends` compute dependencies `JDM-COMPUTE-002`, typed relations `JDM-RELATION-001`, model-class CRUD overrides `JDM-CRUD-001`, static model flags `JDM-MODEL-ATTR-001`, schema generation `JDM-SCHEMA-001`, the first evaluation follow-up fixes `JDM-FIX-COMPUTE-001`/`JDM-FIX-CRUD-001`/`JDM-FIX-REL-001`/`JDM-FIX-SCHEMA-001`, and the second evaluation fixes `JDM-FIX-REENTRY-001`/`JDM-FIX-SIGNATURE-001`/`JDM-FIX-ADMIN-001`) are implemented, covered by 31 BDD scenarios in `features/developer_model_api.feature` / `test/jodoo/core/bdd/DeveloperModelApiBddTest.java`, and verified by `./run-tests.sh`. In addition, JDM Odoo ORM parity Phases 1 and 2 (`JDM-PARITY-DECL-001/002/003/006/007`, `JDM-PARITY-FIELD-001/002/003/004/005/008`, `JDM-PARITY-RS-001..006`, `JDM-PARITY-METH-001/002`) are implemented and verified by 19 BDD scenarios in `features/developer_model_api_parity.feature` / `test/jodoo/core/bdd/DeveloperModelApiParityBddTest.java` (§2.13, §3.4); parity Phases 3 and 4 remain open in §9. Remaining boundaries are listed in §6.2.

**Scope:** A typed, Odoo-like Java developer API for declaring models, fields and business methods, projecting onto the existing meta model and ORM runtime without introducing a second Registry, a second metadata model, or a second method dispatch path.

**Normative terms:** `MUST`, `MUST NOT`, `SHOULD`, and `MAY` carry their RFC 2119/8174 meaning. Requirement identifiers use the `JDM-*` prefix and are stable for later Gherkin/BDD mapping (§7). Odoo ORM parity requirement identifiers use the separate `JDM-PARITY-*` prefix (§9.5).

**Related documents:** [ARCHITECTURE.md](./ARCHITECTURE.md), [ADDON-EXTENSION.md](./ADDON-EXTENSION.md), [PROJECT-ADDON.md](./PROJECT-ADDON.md), [MODULE-LIFECYCLE.md](./MODULE-LIFECYCLE.md), [META-MODEL.md](./META-MODEL.md), [ORM-SEMANTICS.md](./ORM-SEMANTICS.md).

---

## Preamble

### P1. Core design principle

> **Developer API is a projection of the existing Meta Model, not a replacement of the Meta Model.**

A Java model class is a developer-friendly declaration form. At activation time it is compiled into ordinary `ModelDef` / `FieldDef` / `FieldDef`-backed metadata and `jodoo.core.meta.Method` layers. `ModelDef` remains the single intermediate representation (IR) entering `Registry`; `Model` (meta), `Env`, `Call` and the store remain the only runtime.

### P2. Non-goals

The following are explicitly outside the MVP:

- Runtime bytecode generation, dynamic proxies, annotation processing at build time, `JavaCompiler` loading, or runtime source compilation.
- Classpath scanning, `ServiceLoader` discovery, or third-party dependencies.
- Replacing `ModelDef`, `FieldDef`, `Method`, `Call`, `MethodKind`, `Registry`, `RegistryManager`, `Env`, `MetaModelMutations`, or `DeclarativeModelDefCodec`.
- Changing JSON-RPC payloads, webclient protocol shapes, view contracts, or browser assets.
- Server actions, controllers, or AI contributions through model-class static attributes; those stay on `AddonCode`. Model-class `@Constraint` methods are supported (§2.6).

### P3. Naming decision

A developer base class named `jodoo.core.model.Model` cannot coexist with a `@Model` annotation in the same package: two types with the same simple name cannot share a package, and importing both in the same compilation unit is a compile-time error. The developer base class also collides conceptually with the existing composed model `jodoo.core.meta.Model` (`src/jodoo/core/meta/Model.java:9`).

Resolution (implemented):

- Model classes declare Odoo-style static attributes (`_name`, `_inherit`, `_inherits`, `_rec_name`, `_abstract`, `_transient`, ...) instead of class annotations; there is no `@Model`/`@Inherit` annotation.
- Name the developer base class `jodoo.core.orm.Record<T extends Record<T>>`.

This preserves Odoo's model declaration style, makes the recordset semantics explicit, and avoids a second `Model` type. Because of the acyclic package rule (`model` depends only on `meta`; `orm` depends on `expr`/`meta`/`store`; `module` depends on `orm`), the base class `Record<T>` and `ModelSet<T>` live in `jodoo.core.orm` next to `Env`, the field descriptors, `ModelAttributes` and `SqlConstraint` live in `jodoo.core.model`, and the internal compiler lives in `jodoo.core.module`.

---

## 1. Architecture Overview

### 1.1 Current baseline (implemented)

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

### 1.2 Projection pipeline

```plaintext
Developer declarations                         Unified IR                    Runtime
──────────────────────                         ──────────                    ───────

static _name/_inherit class ─┐
  static Field<T>         │  ModelClassCompiler
  public methods          ├─> AddonCode.ModelSpec / ExtensionSpec / MethodSpec
AddonCode.modelClasses() ─┘         │
                                    ▼
AddonCode ModelSpec / ExtensionSpec / MethodSpec  ──> ModelDef + FieldDef + Method layers
ModelDef builder (dynamic, /admin, meta-model)    ──> ModelDef (same IR)
                                                           │
                                                           ▼
                                              Registry.compose (immutable generation)
                                                           │
                                                           ▼
                                              Env / Call / Store (unchanged ORM runtime)
```

`AddonCode.MethodSpec` remains an addon-side contribution record, not an alternative to `ModelDef`: `ModuleManager.defsFor` already converts `MethodSpec` entries into `ModelDef.extendFor(module, model).method(...)` layers (`ModuleManager.java:457-461`). The new compiler feeds the same three records, so the IR and the Registry are untouched.

### 1.3 Implemented components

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

Nothing in the first three rows of §1.1 changes shape or semantics.

---

## 2. Developer Model API

### 2.1 Package and type layout

Developer-facing types are split across two packages to keep the package dependency graph acyclic (§P3): declarations in `jodoo.core.model` (depends only on `meta`), recordset runtime in `jodoo.core.orm` (depends on `expr`, `meta`, `store`), and the internal compiler in `jodoo.core.module`.

| Type | Package | Kind | Purpose |
| :--- | :--- | :--- | :--- |
| `Record<T extends Record<T>>` | `jodoo.core.orm` | abstract class | Recordset-bound model base (see §P3 for naming) |
| `ModelSet<T extends Record<T>>` | `jodoo.core.orm` | final class | Typed facade for `browse` / `create` / `search` |
| `RecordAdapters` | `jodoo.core.orm` | final class | Reflective validation and `MethodSpec` adapters |
| `Field<T>` | `jodoo.core.model` | final class | Immutable field descriptor |
| `fields` | `jodoo.core.model` | final utility class | Static descriptor factories (`fields.Char()`, ...); lower-case name mirrors Odoo's `fields` namespace |
| static model attributes (`_name`, `_inherit`, `_inherits`, `_rec_name`, ...) | model class | class attributes | Odoo-style model declaration and inheritance attributes (`String`, `String`/`String[]`, `Map<String,String>`, flags); see §2.2 |
| `ModelAttributes` | `jodoo.core.model` | final class | Runtime helper resolving a model class's static `_name` |
| `SqlConstraint` | `jodoo.core.model` | record | Declarative unique-constraint descriptor for static `_sql_constraints` |
| `@Constraint` | `jodoo.core.model` | annotation | Marks a public instance method as a record constraint watching the named fields |
| `@depends` | `jodoo.core.model` | annotation | Declares compute dependency field paths for the annotated compute method (Odoo `@api.depends`) |
| `ModelClassCompiler` | `jodoo.core.module` | final internal class | Validates classes and compiles them to `ModelSpec` / `ExtensionSpec` / `MethodSpec` |

### 2.2 Static model declarations (`_name` and `_xxx` attributes)

Model classes are declared with static attributes in the Odoo style (`JDM-API-001`,
`JDM-API-002`, `JDM-API-003`); `ModelClassCompiler` reads only the declaring
class's own strictly static fields:

| Attribute | Java type | Meaning |
| :--- | :--- | :--- |
| `_name` | `String` | New model name: `[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*` (`AddonCode.MODEL`) |
| `_inherit` | `String` or `String[]` | Odoo inheritance: extension target(s), prototype parents or mixins |
| `_inherits` | `Map<String, String>` | `_inherits` delegation entries `delegate model -> local link field` (§2.7) |
| `_abstract` | `boolean` | Abstract model / mixin; rejected on extensions |
| `_rec_name` | `String` | Optional `_rec_name` |
| `_rec_names_search` | `String[]` | Extra `name_search` fields (`JDM-MODEL-ATTR-001`) |
| `_transient` | `boolean` | Odoo `TransientModel` |
| `_transient_max_hours` | `int` | Transient vacuum age limit (0 = none) |
| `_transient_max_count` | `int` | Transient vacuum count limit (0 = none) |
| `_immutable` | `boolean` | Append-only: write/unlink rejected |
| `_description` | `String` | Optional `_description` metadata |
| `_order` | `String` | Optional `_order` default ordering |
| `_parent_store` | `boolean` | Odoo `_parent_store` `parent_path` maintenance |
| `_log_access` | `boolean` | Odoo `_log_access` metadata (audit stamping Phase 4) |
| `_sql_constraints` | `SqlConstraint[]` | Declarative unique metadata (enforced Phase 4) |

Example:

```java
public class AttrChildExt extends Record<AttrChildExt> {        // extension of an existing model
    public static final String _inherit = "attr.child";
    public static final Field<String> ext_note = fields.Char();
}

public class AttrChildModelExt extends Record<AttrChildModelExt> { // _name in _inherit => extension
    public static final String _name = "attr.child";
    public static final String _inherit = "attr.child";
}

public class AttrChild extends Record<AttrChild> {              // other names => prototype parents / mixins
    public static final String _name = "attr.child";
    public static final String[] _inherit = {"attr.base", "attr.mixin"};
}

public class AttrLead extends Record<AttrLead> {
    public static final String _name = "attr.lead";
    public static final Map<String, String> _inherits = Map.of("attr.partner", "partner_id");
    public static final Field<Integer> partner_id = fields.Many2one(AttrPartner.class);
}
```

Rules (`JDM-API-001`, `JDM-API-002`, `JDM-API-003`):

1. A compiled model class MUST be a public top-level or public static nested class, MUST extend `jodoo.core.orm.Record` (directly or through another model class), and MUST expose a public no-argument constructor. The constructor is used only to create short-lived bound recordset views; it MUST NOT perform ORM operations.
2. A class MUST declare at least one of static `_name` or static `_inherit`; a class declaring neither fails activation (`model class must declare static _name or _inherit`). Attributes MUST be declared on the class itself and MUST be `static`; a non-static attribute fails compilation (`model attribute <name> must be static`).
3. `_name` MUST be a non-null `String` matching `AddonCode.MODEL` (`invalid model name: ...`); `_inherit` MUST be a non-null `String` or `String[]` holding at least one valid model identifier without duplicates (`invalid inherit model`, `duplicate inherit model`).
4. A class declaring only `_inherit` is an in-place extension of its first entry and treats the remaining entries as mixins. A class declaring both `_name` and `_inherit` is an extension when `_inherit` contains `_name` (the target is `_name`, remaining entries are mixins) and otherwise a new model whose `_inherit` entries are prototype parents/mixins. An extension class MUST NOT be abstract (`_abstract = true` fails with `abstract model cannot extend an existing model`).
5. New-model classes map to an `AddonCode.ModelSpec` contribution (`AddonCode.java:70-94`) with `name = _name`, `recName`, `abstractModel`, `inherit` and compiled `FieldDef` fields.
6. Extension classes map to an `AddonCode.ExtensionSpec` (`AddonCode.java:102-126`) targeting the extension target with additive fields and constraints, plus `MethodSpec` layers for the target model. The extension class does not own the model and is never itself a recordset type for `env.of`.
7. `_inherits` MUST be a non-null `Map<String, String>` from delegate model name to local link field; entries pass through the same validation and compilation as delegation entries (`_inherits` on an abstract model is rejected) (§2.7).
8. Missing, non-static, null, wrong-typed, malformed, empty or duplicate declarations and invalid flag values fail activation with `IllegalArgumentException` before a Registry generation is published.
9. Model class instances are not entity POJOs and hold no persisted state. All business state is read and written through `Env`; instance fields on model classes are not supported across calls and SHOULD NOT be declared.

`_name`/`_inherit`/`_inherits` declare model structure, while `_rec_name`, `_description`, `_order`, `_parent_store`, `_log_access`, `_rec_names_search`, `_transient`/limits, `_immutable` and `_sql_constraints` declare model flags and metadata, compiled into the existing `ModelDef` fields and runtime behaviors (§2.11, §2.13); extension classes support additive contributions of the same attributes except `_abstract`, with conflicting singleton attributes (`_rec_name`, `_order`, `_description`) rejected at composition.

### 2.3 Field descriptors

```java
public class DemoOrder extends Record<DemoOrder> {
    public static final String _name = "demo.order";

    public static final Field<String> name =
            fields.Char().required().label("Order Name");

    public static final Field<Integer> qty =
            fields.Integer().defaultValue(1);

    public static final Field<Double> amount =
            fields.Float().digits(2);

    public static final Field<Integer> partner_id =
            fields.Many2one(DemoPartner.class);

    public static final Field<List<Integer>> line_ids =
            fields.One2many(DemoOrderLine.class, "order_id");
}
```

`Field<T>` is an immutable descriptor, not data storage (`JDM-FIELD-001`, `JDM-FIELD-002`):

- Every modifier returns a new `Field<T>` carrying the previous attributes; static `final` declarations are safe to share and there is no `.build()` step. `fields.Char()` already returns a `Field<String>`.
- The Java static field identifier is the ORM field name. `partner_id`, `line_ids` and `name` are declared and used with their exact ORM spelling; the name pattern is enforced by `FieldDef.Builder` (`FieldDef.java:245-248`). There is no `.name(...)` modifier and no field-name annotation.
- The compiler scans static `Field` declarations across the class and its non-model Java superclasses base-first (`ModelClassCompiler.compileFields`): each static `Field` is compiled with its own identifier as name; non-static fields and non-`Field` fields are ignored; the same field name declared on both a superclass and subclass fails compilation (`duplicate model field ...`); an inherited static field is not re-registered on an extension subclass.
- Field order is base-first declaration order of non-model superclasses followed by the declaring class; it is presentation-only in jodoo (views and `ir.ui.view` define visible order). Models MUST NOT rely on cross-JVM field declaration order.
- Every modifier maps 1:1 to an existing `FieldDef.Builder` method: `label`, `required()`, `readonly()`, `defaultValue(T)`, `selectionLabel(String key, String label)`, `compute(String expression, String... dependsOn)`, `computeMethod(String method, String... dependsOn)`, `store(boolean)`, `inverse(String)`, `related(String path)`, `defaultMethod(String method)`, `help(String)`, `index(boolean)`, `copy(boolean)`, `domain(String)`/`domain(List<?>)`, `context(String)`, `digits(int decimalPlaces)`, `precision(String name)`, `currencyField(String field)`, `groups(String...)`, `companyDependent()`, `translate()`, `mask(String policy, String... revealGroups)`, `protect(String mode, String keyId)`, `track()`, `ondelete(OnDelete)` (including `SET_DEFAULT`), `srid(int)`, `geometryType(String)`.
- `related(path)` declares a related field: `FieldDef.related` implies `depends = List.of(path)`, defaults to readonly unless `.readonly(false)`, rejects blank/malformed paths and compute/related conflicts at descriptor build time, and is validated against composed metadata at activation; stored related values recompute through the existing trigger/rank/flush machinery and non-stored related values evaluate on read through `Values.path` (§2.13).
- `defaultMethod(name)` registers a callable default method: the referenced public static method must take `Env` as its only parameter and return a field-compatible value; `defaultValue` and `defaultMethod` are mutually exclusive. Defaults resolve in order `default_*` context override, `defaultValue`, `defaultMethod`.
- `help`, `index`, `copy`, `domain` and `context` are additive field attributes: blank `help`/`domain`/`context` fail validation; `domain`/`context` lists are stored as JSON strings; all five project through `ModelIntrospector`, `ModelApiSchema` and `fields_get` (§2.13).
- `compute(...)` stores the existing `Expr` expression string and its `depends` list (`FieldDef.Builder.compute`, `FieldDef.java:285-294`).
- `computeMethod(method, dependsOn...)` stores a Java compute method name (`FieldDef.computeMethod`, `FieldDef.java:25`; `FieldDef.Builder.computeMethod`, `FieldDef.java:295-304`) evaluated through method layers (§2.8).
- Relation descriptors created with `fields.Many2one(Class)` / `One2many(Class, inverse)` / `Many2many(Class)` retain the comodel class (`Field.comodelClass()`) and support typed relation accessors (§2.10).
- `digits(int)` is the decimal-places form supported by the current builder (`FieldDef.java:285-291`), not the Odoo two-element `(total, places)` tuple; named precision uses `precision("...")`.

Descriptor factories and Java type mapping:

| Factory | `T` | `FieldType` | Value observed by `get` | Notes |
| :--- | :--- | :--- | :--- | :--- |
| `fields.Char()` | `String` | `CHAR` | `String` | |
| `fields.Text()` | `String` | `TEXT` | `String` | |
| `fields.Html()` | `String` | `HTML` | `String` | |
| `fields.Integer()` | `Integer` | `INTEGER` | `Integer` | |
| `fields.Float()` | `Double` | `FLOAT` | `Double` | `.digits(int)` applies |
| `fields.Monetary()` | `Double` | `MONETARY` | `Double` | `.currencyField("currency_id")` |
| `fields.Boolean()` | `Boolean` | `BOOLEAN` | `Boolean` | |
| `fields.Date()` | `String` | `DATE` | `String` | Stored ISO string; typed `getDate`/`setDate` wrap `java.time.LocalDate` |
| `fields.DateTime()` | `String` | `DATETIME` | `String` | Stored string; typed `getInstant`/`setInstant` wrap `java.time.Instant` |
| `fields.Selection(String... keys)` | `String` | `SELECTION` | `String` | Labels via `.selectionLabel(key, label)` |
| `fields.Many2one(Class<? extends Record<?>> comodel)` | `Integer` | `MANY2ONE` | `Integer` or `null` | Comodel name from target class static `_name` |
| `fields.One2many(Class<? extends Record<?>> comodel, String inverse)` | `List<Integer>` | `ONE2MANY` | `List<Integer>` | Sets `comodel` and `inverse` |
| `fields.Many2many(Class<? extends Record<?>> comodel)` | `List<Integer>` | `MANY2MANY` | `List<Integer>` | |
| `fields.Binary()` | `String` | `BINARY` | `String` | Existing runtime representation |
| `fields.Image()` | `String` | `IMAGE` | `String` | Existing runtime representation |
| `fields.Json()` | `Object` | `JSON` | `Object` | Maps/lists/scalars |
| `fields.Geometry()` | `String` | `GEOMETRY` | `String` | WKT string as produced by `GeoGeometry` |
| `fields.Reference()` | `String` | `REFERENCE` | `String` | `"model,id"` notation; typed `getReference`/`setReference` wrap `ReferenceValue` |
| `fields.Priority()` | `String` | `SELECTION` | `String` | Odoo priority metadata (selection values) |
| `fields.Properties()` | `Object` | `JSON` | `Object` | Odoo properties metadata (map/list payload) |

The value column matches existing `Values.coerce` behavior (`src/jodoo/core/expr/Values.java:109-128`): `INTEGER` is `Integer`, `FLOAT`/`MONETARY` are `Double`, `BOOLEAN` is `Boolean`, and `CHAR`/`TEXT`/`HTML`/`DATE`/`DATETIME`/`SELECTION`/`BINARY`/`IMAGE` are strings.

### 2.4 Java methods as method layers

Public methods declared by the model class become method layers (`JDM-METHOD-001`):

| Java declaration | `MethodKind` | Execution context |
| :--- | :--- | :--- |
| `public` instance method | `RECORD` | `this` is the bound recordset (`env` + non-empty `ids`) |
| `public static` method | `MODEL` | First parameter MUST be `Env`; it is injected and is not an RPC argument |
| `private` / `protected` / package-private method | none | Internal helper; never becomes a layer |

Additional rules:

1. The method name MUST match `[a-z_][a-z0-9_]*` (`AddonCode.METHOD`) and MUST be unique among action methods in the class; overloaded public methods are rejected at activation.
2. Synthetic and bridge methods, `Object` methods, and methods inherited from `Record` or from a model Java parent (a class declaring static `_name` or `_inherit`) are never registered (the latter keeps Java `super` distinct from method layers). Public instance methods declared on non-model Java superclasses (for example a shared abstract compute base, including package-private superclasses) are compiled as layers of the concrete model subclass, so parent-class compute methods resolve normally; non-model static helpers and non-method public helpers are ignored.
3. Public instance methods whose names are in `CrudMethods.CANONICAL` (`create`, `write`, `unlink`, `read`, `search`, `search_count`, `search_read`, `read_group`, `name_get`, `name_search`, plus parity helpers `copy`, `default_get`, `name_create`, `fields_get`, `create_multi`, `onchange`) are supported as canonical override layers (`JDM-CRUD-001`, §2.9, §2.13): they compile with `MethodKind.UNDECLARED` and canonical arguments, are entered through `CrudMethods.invoke`, and delegate downward with `invokeSuper(args)` / `superWith(vals)`; snake_case names and camelCase aliases (`copyRecord`, `defaultGet`, `nameCreate`, `fieldsGet`, `createMulti`, `searchCount`, `searchRead`, `readGroup`, `nameGet`, `nameSearch`) map to the same layers. Static CRUD declarations are rejected with `IllegalArgumentException`.
4. Instance methods receive the positional `args` of the method layer converted to their declared parameter types. Supported parameter types: `String`, `boolean`/`Boolean`, `int`/`Integer`, `long`/`Long`, `double`/`Double`, `List<?>`, `Map<String, Object>`, `Object`, typed `Record<C>` and typed `ModelSet<C>` parameters (§2.13). A trailing `@Kwargs Map<String, Object>` parameter receives RPC/call kwargs; positional arity is fixed (optional/kwargs methods accept the positional prefix and an empty map when kwargs are absent). Numeric conversion is exact (fractional values are not truncated and out-of-range `long` values are rejected); `Object` parameters accept only JSON-compatible values (null, String, Boolean, finite Number, List, string-keyed Map); `null` for primitive parameters and wrong/foreign/incompatible arguments fail with `IllegalArgumentException`.
5. A `MODEL` static method's first parameter is always `Env` and is supplied by the adapter; remaining parameters follow rule 4. `MethodKind.MODEL` dispatch already normalizes the recordset to empty (`Model.java:58-61`) and forbids `self` field reads on `Call` (`Call.java:111-115`).
6. Return values are passed through unchanged. A `void` method returns `null`. `InvocationTargetException` is unwrapped and the original exception is propagated to the caller.
7. Business methods that must respect all addons' extensions are invoked through layer dispatch (`record.call("action_confirm", args)`, `env.invoke(...)`, JSON-RPC, controllers). A direct Java call is defined in §4.2.

### 2.5 Example (declaration)

```java
public class DemoOrder extends Record<DemoOrder> {
    public static final String _name = "demo.order";

    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> qty = fields.Integer().defaultValue(1);
    public static final Field<Double> amount = fields.Float().digits(2);

    /** RECORD layer: invoked on any recordset of demo.order. */
    public boolean action_double_qty() throws Exception {
        Integer current = get(qty);
        set(qty, current == null ? 0 : current * 2);
        return true;
    }

    /** MODEL layer: Env is injected; not part of RPC arguments. */
    public static Object count_orders(Env env) {
        return env.search("demo.order", List.of()).size();
    }
}
```

### 2.6 Model-class constraints (`JDM-CONSTRAINT-001`)

`@Constraint({"qty", "amount"})` on a public instance method registers the method
as a normal `RECORD` layer and adds a `jodoo.core.meta.Constraint(fields, method)`
entry to the owning model or extension `ModelDef`:

```java
@Constraint({"qty", "amount"})
public void _check_amounts() throws Exception {
    Integer q = get(qty);
    if (q != null && q < 0) throw new IllegalArgumentException("qty must be non-negative");
}
```

Rules:

1. The annotation value is a non-empty list of unique field identifiers matching
   `[a-z_][a-z0-9_]*`; empty lists, invalid names and duplicates are rejected at
   compilation before any generation is published.
2. Only public instance methods may carry `@Constraint`; a static or non-public
   annotated method fails compilation with `IllegalArgumentException`.
3. Constraints execute through the existing `Env.flush` path via
   `sudo().invoke(model, ids, methodName)`, so the method runs on the composed
   layer chain (later extension overrides can delegate with `invokeSuper`) and
   constraint failures roll back the create/write transaction. The method throws
   a runtime exception (for example `IllegalArgumentException`) to reject a record.
4. Extension classes may add constraints to an existing foreign model; they are
   withdrawn on uninstall because they live on the extension `ModelDef`.


### 2.7 `_inherits` delegation (`JDM-INHERITS-001`)

The static `public static final Map<String, String> _inherits = Map.of("demo.partner", "partner_id")`
attribute declares Odoo `_inherits` delegation entries (`JDM-API-003`). Each
entry is `delegateModel -> linkField`, where `linkField` is a local Many2one field
whose comodel is `delegateModel`:

```java
public class DemoLead extends Record<DemoLead> {
    public static final String _name = "demo.lead";
    public static final Map<String, String> _inherits = Map.of("demo.partner", "partner_id");
    public static final Field<String> title = fields.Char();
    public static final Field<Integer> partner_id = fields.Many2one(DemoPartner.class);

    public String action_partner_name() throws Exception {
        return get(DemoPartner.name);
    }
}
```

Rules:

1. Entries are validated at compilation: non-null `Map<String, String>` with
   non-null non-empty model and link-field identifiers matching
   `AddonCode.MODEL` / `AddonCode.METHOD`, no duplicate delegate model and no
   duplicate link field; `_abstract = true` with `_inherits` is rejected. Invalid
   declarations fail before publication.
2. Valid entries compile to `ModelDef.Builder.inherits(model, field)` and appear
   in `ModelDef.delegates` / `Model.delegates()`. Existing `Registry.expandDelegation`
   exposes delegate fields as proxy fields (`Model.isProxyField(field)` /
   `proxyOf(field)`) and validates at compose time that the delegate exists, is
   concrete, that the link is a Many2one to the delegate and that no delegation
   cycle exists.
3. Proxy fields are read and written through the link by `Env`; creating a child
   with delegated values and no link auto-creates the delegate record. Typed
   reads may use the delegate model's `Field` descriptor on the child recordset
   (for example `get(DemoPartner.name)`).
4. Delegation entries are ordinary `ModelDef` metadata: new-model entries are
   owned by and withdrawn with the owning model on uninstall; extension entries
   are withdrawn with the extension delta.

### 2.8 Java compute methods (`JDM-COMPUTE-001`, `JDM-COMPUTE-002`)

`Field.computeMethod(String method, String... dependsOn)` declares a field
computed by a public instance Java method layer on the same model class:

```java
public static final Field<Double> java_total =
        fields.Float().computeMethod("_compute_total", "qty", "amount");
public static final Field<Double> java_live =
        fields.Float().computeMethod("_compute_total", "qty", "amount").store(false);

public Double _compute_total() {
    Integer q = get(qty);
    Double a = get(amount);
    return (q == null ? 0 : q) * (a == null ? 0.0 : a);
}
```

Dependencies may alternatively be declared Odoo-style on the compute method
itself with `@depends` (`jodoo.core.model.depends`, `JDM-COMPUTE-002`):

```java
public static final Field<Double> java_total =
        fields.Float().computeMethod("_compute_total");

@depends({"qty", "amount"})
public Double _compute_total() {
    Integer q = get(qty);
    Double a = get(amount);
    return (q == null ? 0 : q) * (a == null ? 0.0 : a);
}
```

Rules:

1. The declared method MUST be a public, non-static, no-argument method
   declared on the same class or inherited from a non-model Java superclass
   (including package-private superclasses), returning a value or `void`; missing, static or parameterized methods fail
   compilation before publication (`ModelClassCompiler.validateComputeMethods`).
   A value-returning method's return type MUST be compatible with the field's
   Java type (`String` for text-like fields, `int`/`Integer` for integer and
   many2one fields, `double`/`Double`/`Number` for float and monetary fields,
   `boolean`/`Boolean` for boolean, `List` for x2many and `Object`/JSON values
   for JSON); incompatible return types fail compilation. A `void` compute
   method assigns its field through `Record.set`/`Record.setRelated` and is
   compiled with `FieldDef.computeVoid = true`
   (`ModelClassCompiler.markVoidComputes`, `FieldDef.withComputeVoid`).
2. `FieldDef.computeMethod` is a separate attribute from `FieldDef.compute`
   (expression); a field cannot have both, and either form marks the field
   `isComputed()` and `readonly`.
3. `Env.flush` evaluates stored compute methods in dependency rank order and
   persists changed values with the same transaction/trigger path as `Expr`
   computes; `Env.read` evaluates non-stored (`store(false)`) compute methods on
   demand and never stores the result. A void stored compute method runs once
   per flush batch for all pending ids (`evaluateComputeBatch`) and a void
   non-stored compute method runs once per batched `Env.read`/`searchRead`
   column for all selected ids (`precomputeVoidNonStored`) instead of once per
   record, while a value-returning method runs per id; stored results persist
   through `storeComputed`.
   Self-assignments inside the method body are captured by a `ComputeFrame`
   stack (`Env.beginCompute`/`stageCompute`), so the method may write the field
   through `set` without writing to the store prematurely. The compute method
   is invoked through its registered layer as superuser, so `get`/`set` still
   use Env ACL and proxy semantics; a checked exception is wrapped in
   `IllegalStateException`. An extension class may override a Java compute
   method and wrap it with `invokeSuper(...)` like any other method layer
   (`model_api_compute_ext` fixture).
4. `dependsOn` registers the same compute triggers and topological rank edges as
   expression computes (`Registry.buildTriggersAndRank`), including dotted
   dependencies, multi-level compute chains (for example
   `double_total -> java_total -> qty`) and `_inherits` proxy edges.
5. `ModelIntrospector.fields_get` reports `compute: true` and
   `compute_method: "<name>"` (plus `compute_void: true` for void methods);
   `ModelApiSchema` reports `compute_method`, `compute_void` and `depends`.
   `DeclarativeModelDefCodec` and `MetaModelCodec` intentionally do not
   serialize compute method names or method bodies (Java code stays local to
   each node, like all method layers).
6. `@depends({"field", "relation.field", ...})` on the compute method is the
   method-level alternative to `dependsOn` arguments (`JDM-COMPUTE-002`). The
   compiler validates the annotated method (public instance, no parameters,
   not a CRUD-base override) and its paths (`[a-z_][a-z0-9_]*` segments joined
   by `.`; non-empty, no duplicates) before publication, records them on the
   `ModelDef` and merges them (deduplicated, order preserved) into every field
   whose `computeMethod` names that method in addition to any explicit
   `dependsOn`. A model or extension `@depends` method that matches no
   composed compute field fails activation (`depends method is not a compute
   method`). Extension overrides may add `@depends` paths; they merge into the
   composed field's `depends` during composition, and all existing trigger,
   rank, dotted/`_inherits` propagation, unknown-field, self-dependency and
   cycle detection behavior applies unchanged.

### 2.9 Model-class CRUD overrides (`JDM-CRUD-001`)

A model class may declare public instance methods whose names are in
`CrudMethods.CANONICAL` (`create`, `write`, `unlink`, `read`, `search`,
`search_count`, `search_read`, `read_group`, `name_get`, `name_search`, plus
parity helpers `copy`, `default_get`, `name_create`, `fields_get`,
`create_multi`, `onchange`). They receive the canonical
positional arguments of the existing CRUD chain and use `invokeSuper(args)` to
reach the base ORM layer through `CrudMethods.invokeBase`:

```java
public class DemoNote extends Record<DemoNote> {
    public static final String _name = "demo.note";
    public static final Field<String> name = fields.Char().required();

    public int create(Map<String, Object> vals) throws Exception {
        Map<String, Object> next = new LinkedHashMap<>(vals);
        next.put("name", String.valueOf(next.get("name")) + ":cls");
        return ((Number) invokeSuper(next)).intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        if ("deny".equals(vals.get("name"))) throw new IllegalArgumentException("write denied");
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    public List<Integer> search(List<Object> domain, Map<String, Object> kw) throws Exception {
        return (List<Integer>) invokeSuper(extendDomain(domain), kw);
    }
}
```

Rules:

1. CRUD override methods compile with `MethodKind.UNDECLARED` (not `RECORD`) so
   entry points that call them with an empty id list (`create`, `search`, ...)
   succeed; the bound `Record` view still exposes the call's ids (`self`). Static
   CRUD declarations fail compilation with `IllegalArgumentException`, and every
   override is validated against its canonical signature before publication:
   parameter count, parameter types (`Map`, `List`, `String`, `int`) and return
   type (`int`/`Integer`/`Number` for `create`/`search_count`,
   `boolean`/`Boolean` for `write`/`unlink`, `List` for the read/search/name
   methods) are all checked (`ModelClassCompiler.validateCrudSignature`).
2. Canonical signatures follow `CrudMethods`:
   `create(vals)` (1), `write(ids, vals)` (2), `unlink(ids)` (1),
   `read(ids, fields)` (2), `search(domain, kw)` (2),
   `search_count(domain, kw)` (2), `search_read(domain, fields, kw)` (3),
   `read_group(groupby, aggregates, domain, kw)` (4), `name_get(ids)` (1),
   `name_search(needle, domain, limit[, operator])` (3 or 4),
   `copy(ids, defaults)` (2, returns `List<Integer>`/`Number`),
   `default_get(fields)` (1, returns `Map`), `name_create(name)` (1, returns
   `List`), `fields_get(requested)` (1, returns `Map`),
   `create_multi(listOfMaps)` (1, returns `List<Integer>`),
   `onchange(values, field_name, field_onchange)` (3, returns `Map`). Java methods may
   use the ORM snake_case names or the camelCase aliases `searchCount`,
   `searchRead`, `readGroup`, `nameGet`, `nameSearch`, `createMulti`,
   `copyRecord`, `defaultGet`, `nameCreate` and `fieldsGet`, which
   `CrudMethods.canonicalName` maps to the ORM layer name. `create` RPC/typed
   input accepts one map or a list of maps; the list shape enters the
   `create_multi` layer chain with `create` per-item fallback when no batch
   override exists (§3.4). Supported Java parameter types are the same as
   ordinary method layers (§2.4 rule 4), including typed `Record`/`ModelSet`
   and trailing `@Kwargs`. A three- or four-parameter `name_search` override is
   accepted; `RecordAdapters` supplies `ilike` or drops the trailing operator
   when call arity differs.
3. Existing dispatchers (`MethodDispatcher`, `WebClientProtocol`,
   `Env.invoke`, `ModelSet.create`/`search`/`searchCount`/`read`/`write`/
   `unlink`/`nameGet`/`searchRead`/`readGroup`/`nameSearch`) enter the layer
   through `CrudMethods.invoke`; models without a layer keep the direct `Env`
   path. Typed `Record.get`/`read` route through the CRUD `read` chain,
   `Record.set`/`write` through the CRUD `write` chain, `Record.unlink` through
   `unlink` and `Record.nameGet` through `name_get`, so overrides observe typed
   accessor traffic as well. While a `read` override is executing for a model,
   `Env` tracks the active chain and typed `Record.get`/`Record.read` bypass it
   and read directly through `Env`, so a `read` override may call typed getters
   without recursing; `Record.getRaw(field)` always reads directly through
   `Env`. Inside the
   method, `invokeSuper(args)` and `Call.superWith(vals)` delegate to the
   previous layer or to the base ORM method (`Call.invokeSuper`,
   `Call.java:100-110`). CRUD overrides are also subject to the existing
   `Env` ACL checks performed by the base layer.
4. `Model.methodKind("<base>")` is `UNDECLARED` and `methodChain` lists the
   Java layers in addon order; extension classes may stack CRUD layers the same
   way as any other method (for example `DemoNoteExt` stacking `create` and
   `search` on `demo.note`).

### 2.10 Typed relation accessors (`JDM-RELATION-001`)

Relation descriptors remember their comodel class, and `Record<T>` exposes two
typed accessors in addition to the id-based `get`/`set`:

```java
public final <R extends Record<R>> R getMany2one(Field<Integer> field); // null when unset
public final <R extends Record<R>> R related(Field<?> field);            // typed comodel recordset
```

Rules:

1. `getMany2one(field)` requires a `Many2one` descriptor, reads the current
   record's link id and returns the comodel record bound to the same `Env`; it
   returns `null` when the field is unset or the recordset is empty. If the
   linked comodel id does not exist in the store/state it raises
   `IllegalArgumentException` (`missing <comodel> record #<id>`).
2. `related(field)` accepts `Many2one`, `One2many` or `Many2many` descriptors and
   returns a typed comodel recordset (`Record` subclass) bound to the same `Env`
   with the record's related ids; unset relations return an empty typed
   recordset (`isEmpty()` true), never `null`. Every related id is checked for
   existence against the comodel and missing ids raise `IllegalArgumentException`.
3. Both accessors validate that the descriptor is relational and carries a
   comodel class (`Field.comodelClass()`, populated by the `fields.*` relation
   factories); scalar fields or hand-built descriptors without a class raise
   `IllegalArgumentException`.
4. Typed relation write helpers `setMany2one(Field<Integer>, R)` and
   `setRelated(Field<List<Integer>>, R)` enforce that the record belongs to the
   same `Env` and to the descriptor's comodel before writing the id/list through
   `set`, so cross-Env or wrong-comodel records fail with
   `IllegalArgumentException`; passing `null`/an empty recordset clears the
   link, and non-relation descriptors fail explicitly.
5. `get(field)` / `set(field, value)` keep their id-based contract (`Integer` /
   `List<Integer>`); `get` goes through the CRUD `read` chain (so read overrides
   observe it) and `set` goes through the CRUD `write` chain (unless a compute
   frame captures the self-assignment). The accessors do not bypass ACL or
   compute semantics: they read through `Env` and browse through
   `env.of(comodelClass)`.
6. The comodel model name in the descriptor and the comodel class's static `_name`
   agree by construction in the factories; a custom descriptor bound
   to a class that is not installed in the pinned Registry fails in `env.of`
   with `IllegalArgumentException`.

### 2.11 Static model flags (`JDM-MODEL-ATTR-001`)

Model classes expose static flags `_transient`, `_transient_max_hours`,
`_transient_max_count`, `_immutable` and `_rec_names_search`; `ModelClassCompiler`
maps them to the existing `ModelDef.Builder` flags (`ModelDef.java:173-192`) and
`Registry.compose` propagates them through extension/prototype resolution
(`Registry.java:275-315`):

| Attribute (static) | `ModelDef` / `Model` field | Runtime behavior |
| :--- | :--- | :--- |
| `_transient = true` | `transientModel` | `_transient_vacuum` method, `create_date` defaulting, `transientVacuum` enforcement |
| `_transient_max_hours = n` / `_transient_max_count = n` | same (0 = no limit) | age/count vacuum limits; implies transient |
| `_immutable = true` | `immutable` | `Env.write` / `Env.unlink` reject with `IllegalArgumentException` |
| `_rec_names_search = {"name", "code"}` | `recNamesSearch` | `Env.nameSearch` searches all listed fields |

Rules:

1. `_transient_max_hours` / `_transient_max_count` MUST be non-negative `int`s;
   negative values fail compilation. `_rec_names_search` entries MUST match
   `[a-z_][a-z0-9_]*` and be unique; invalid entries fail compilation.
2. `_immutable = true` together with `_transient = true` or nonzero transient
   limits is rejected (`immutable model cannot be transient`).
3. Flags are merged from declaring and inheriting definitions through Registry composition; extension classes support additive contributions of `_rec_name`, `_description`, `_order`, `_log_access`, `_rec_names_search`, `_transient`/limits, `_immutable`, `_parent_store` and `_sql_constraints` (not `_abstract`). Conflicting singleton attributes (`_rec_name`, `_order`, `_description`) on the same target fail before publication; `_immutable` + `_transient`/limits and negative transient limits fail compilation. `_log_access` is metadata only until parity Phase 4; `_sql_constraints` metadata is validated but not enforced until Phase 4.
4. `ModelIntrospector.models` exposes `transient`, `immutable`,
   `rec_names_search` and `annotations`; `ModelApiSchema` exposes the same plus
   transient limits.

### 2.12 Schema generation and declaration metadata (`JDM-SCHEMA-001`)

`jodoo.core.model.ModelApiSchema` (`ModelApiSchema.java:18`) generates stable
JSON-friendly API documentation from the composed Registry:

```java
public static Map<String, Object> schema(Registry reg);
public static Map<String, Object> schema(Registry reg, String modelName);
public static String json(Registry reg);
public static String json(Registry reg, String modelName);
```

The metadata documents declare `kind` (`model_api_index` or `model_api`) and
`json_schema_dialect` (`ModelApiSchema.JSON_SCHEMA_DIALECT`, draft 2020-12)
instead of a top-level `$schema`; only the embedded `json_schema` payload is a
standard JSON Schema and carries `$schema`. The per-model document
contains `schema_version`, `model`, `modules`, `annotations`, `annotation`,
`annotation_sources`, `abstract`, `transient`, `immutable`,
`transient_max_hours`, `transient_max_count`, `rec_name`, `rec_names_search`,
`inherit`, `mixins`, `inherits`, `fields` (type, label/string, required,
readonly, compute, compute_expression, compute_method, compute_void, depends,
store, searchability flags, comodel/relation/inverse, selection, default,
ondelete, digits, precision, currency_field, groups, company_dependent,
translate, mask, reveal_groups, protect, key_id, srid, geometry_type, track,
proxy, related), `json_schema`, `methods` (`kind`, layer `layers`, `modules`)
and `constraints` (`fields`, `method`). The whole-registry document wraps models
in a name-keyed `models` map plus `generation`. Unknown models raise
`IllegalArgumentException`.

`json_schema` is a standard JSON Schema object describing a record payload:
`type: "object"`, `properties` mapped by field type (strings/scalars,
`integer`/`number`/`boolean`, `array` of `integer` for x2many, `x-comodel` and
`enum` extensions), `required` for writable required fields,
`readOnly`/`x-computed` flags and `additionalProperties: false`.

Declaration metadata is captured at compilation (`annotation = "Model"` for a
new-model class or `"Inherit"` for an extension class, `java_class = "<fully
qualified class>"`) into `ModelDef.annotations`, and each declaration source is
also recorded as a `ModelDef.AnnotationSource(annotation, java_class, module)` in
`ModelDef.annotationSources`. `Registry` merges all sources in composition order
into `Model.annotationSources`, so a composed model keeps multiple extension
classes instead of overwriting them. Both `ModelIntrospector.models`
and `ModelApiSchema` expose `annotations` and `annotation_sources`, and
`DeclarativeModelDefCodec` round-trips `annotation_sources` while still omitting
method bodies.

The RPC/webclient method `jdm_model_schema` returns
`ModelApiSchema.schema(env.reg, model)` for the addressed model. There is no
`/admin/jdm` HTML route and no `/admin` JSON `jdm_schema` action; schema
generation is read-only metadata projection and does not register methods,
mutate `ir.model*` or change `fields_get`.

---

### 2.13 Odoo ORM parity API (Phases 1–2 and implemented Phase 4 items)

`JDM-PARITY-*` Phases 1 and 2 plus the implemented Phase 4 items
(`JDM-PARITY-FIELD-006`, `JDM-PARITY-ONCHANGE-001`) extend the JDM surface
without adding a second registry, dispatch path or metadata store; the
requirement register, permanent boundaries and remaining open items are in §9:

- **Declaration metadata**: static attributes `_description`,
  `_order`, `_parent_store`, `_log_access`, `_sql_constraints`, `_rec_names_search`;
  non-model superclass static `Field` inheritance with duplicate rejection;
  default ordering validated against stored/relational paths and applied by
  `Env` selection when `Query.order` is unset; `parentStore` validates a stored
  self-referential `parent_id` Many2one, auto-adds stored `CHAR parent_path`
  and maintains subtree paths on create/write/unlink.
- **Field descriptors**: `help`, `index`, `copy`, `domain`/`domain(List)`,
  `context`, `related(path)`, `defaultMethod(name)`, `OnDelete.SET_DEFAULT`
  (resolved through `defaultValue` / `defaultMethod`), `fields.Priority()`,
  `fields.Properties()`, and typed temporal/reference helpers
  `Record.getDate`/`setDate` (`LocalDate`), `getInstant`/`setInstant`
  (`Instant`) and `getReference`/`setReference` (`ReferenceValue`). New value
  singleton accessors require exactly one record and throw
  `IllegalStateException` naming the count for empty and multi-record sets;
  legacy `get`/`getRaw`/`set` keep first-record/empty-null/write-all behavior.
- **Metadata projection**: `ModelIntrospector.models`, `ModelApiSchema` and
  `fields_get` expose `description`, `order`, `parent_store`, `log_access`,
  `sql_constraints`, `kwargs_methods`, field `help`/`index`/`copy`/`domain`/
  `context`/`related`/`default_method` and related metadata; `Env.fieldsGet`
  applies field visibility filtering only (no extra model ACL check).
- **Commands**: `jodoo.core.orm.Command` provides `CREATE`, `UPDATE`, `DELETE`,
  `UNLINK`, `LINK`, `CLEAR`, `SET` factories and tuple parsing; `Env` executes
  commands in order for x2many writes/creates with inverse sync, existence
  validation, compute/constraint triggers and rollback, and rejects malformed
  codes, arity, mixings, scalar-field commands and foreign-Env/foreign-model
  targets with explicit `IllegalArgumentException`s.
- **Typed recordsets**: `Record<T>` adds `ensureOne`, `exists`,
  `filtered(Predicate)`, `filteredDomain`, `mapped`, `sorted`, `union`,
  `subtract`, `intersect`, `copy()`/`copy(Map)`, `fetch(String...)`,
  `set(Field, Command)` and `callKw`; `ModelSet<T>` adds list `create`,
  `create(List<Map>)`, `copy`, `defaultGet`, `nameCreate`, `fieldsGet`,
  `callKw` and `searchFetch` (List/Query). Operations preserve Env identity,
  model/class identity, order, ACL and override dispatch; mismatched operands
  fail explicitly.
- **Copy and batch create**: `Env.copy`/`Record.copy`/`ModelSet.copy` copy
  stored fields per `Field.copy`, skip `id`/audit/proxy/link fields, copy o2m
  children and `_inherits` delegates, apply defaults as overrides, and run in
  one transaction with full rollback. `Env.createMulti`/`ModelSet.create(List)`
  run one transaction preserving order, using per-item `create` overrides when
  no `create_multi` layer exists, and rejecting non-map items.
- **Typed method adaptation**: `RecordAdapters` converts typed `Record<C>`
  parameters from single ids, id lists or same-Env records, and typed
  `ModelSet<C>` parameters from `null`, same-Env typed ModelSets or same-Env
  records (bare ids/lists are rejected for `ModelSet`); `@Kwargs` is a trailing
  `Map` parameter, `callKw` forwards named arguments, and `MethodDispatcher`/
  `RpcServer` reject kwargs on methods without `@Kwargs` rather than dropping
  them.
- **Related fields**: `Field.related(path)` stores `related` and derives
  `depends`; non-stored related reads evaluate `Values.path` on demand; stored
  related uses the expression-compute path (`isComputed()` includes related)
  and recomputes through triggers/rank/flush on field, link or delegate changes
  (including `_inherits` proxy edges). Invalid paths, non-relational segments,
  missing first-hop fields/comodels, compute/related conflicts and cycles fail
  at compile/activation before publication.
- **Computed-field inverse write-back**: `Field.inverseMethod(name)` /
  `FieldDef.inverseMethod` (metadata `inverse_method` in introspection,
  `fields_get`, `ModelApiSchema` and `DeclarativeModelDefCodec`) is valid only
  on computed fields and references a public instance method with one
  value-compatible parameter (`Object` allowed) returning `void`; declaration
  errors (unknown/static/wrong arity/incompatible parameter/non-void/non-computed)
  fail compile or activation before publication. `Env.write` on the computed
  field validates the value and invokes the inverse inside the current Env
  transaction/undo/ACL boundary; recursive re-entry into the same field row
  raises `IllegalStateException` containing `recursive inverse write`, and any
  failure rolls back the inverse writes.
- **ORM onchange core and `@Onchange`**: `jodoo.core.orm.OnchangeService`
  evaluates unsaved form values on a non-persisting overlay (only the target
  record row is writable; automation/track/bus hooks are skipped);
  `jodoo.core.web.OnchangeService` delegates to it preserving web payloads,
  and `ModelSet.onchange(values, fieldName)` exposes the typed facade.
  `@Onchange({"field", ...})` on public instance no-argument methods compiles
  to `ModelDef.onchangeMethods` (rejecting private/static/parameterized/empty/
  invalid/duplicate/CRUD-name declarations and unknown trigger fields before
  publication). Triggered methods run in deterministic method-map order,
  dependent expression and `computeMethod` computes refresh on changed or
  staged triggers, and a legacy three-parameter `onchange` layer runs on top
  with `CrudMethods.invokeBase("onchange")` returning the staged base so
  `invokeSuper` composes; ACL filters visible input and output value/domain
  leaves, and failures propagate without persisting or polluting later calls.

## 3. Typed Recordset

### 3.1 `env.of(Class<T>)` and `ModelSet<T>`

```java
// Existing static helper stays unchanged: Env.of(CallContext) at Env.java:1501.
// New instance overload:
public <T extends Record<T>> ModelSet<T> of(Class<T> type);
```

`ModelSet<T>` API:

```java
public final class ModelSet<T extends Record<T>> {
    public Class<T> modelClass();
    public String modelName();

    public T browse(int... ids);
    public T browse(List<Integer> ids);
    public T create(Map<String, Object> values) throws Exception;
    public T search(List<Object> domain);
    public T search(Query query);
    public int searchCount(List<Object> domain);
    public int searchCount(Query query);
    public List<Map<String, Object>> read(List<Integer> ids, String... fields) throws Exception;
    public void write(List<Integer> ids, Map<String, Object> values) throws Exception;
    public boolean unlink(List<Integer> ids) throws Exception;
    public List<Map<String, Object>> nameGet(List<Integer> ids) throws Exception;
    public List<Map<String, Object>> searchRead(List<Object> domain, String... fields) throws Exception;
    public List<Map<String, Object>> searchRead(Query query, String... fields) throws Exception;
    public List<Map<String, Object>> readGroup(List<String> groupby, List<String> aggregates, List<Object> domain) throws Exception;
    public List<Map<String, Object>> readGroup(Query query, List<String> groupby, List<String> aggregates) throws Exception;
    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain, int limit) throws Exception;
    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain, int limit, String operator) throws Exception;
}
```

Rules (`JDM-RS-001`):

1. `env.of(type)` inspects the runtime static `_name` attribute of `type` (`jodoo.core.model.ModelAttributes.modelName`) to resolve the model name; it does not keep a global class map. A class without a static `_name` (including extension-only classes), or a model absent from `env.reg` (module not installed in this generation), fails with `IllegalArgumentException`.
2. The returned `ModelSet` and every recordset it creates are bound to the same `Env` instance: same uid, ACL, context, transaction state, and pinned Registry generation (`Env` constructors `Env.java:353-355`). `env.sudo()` or other Env views produce additional bound facades against the same generation.
3. `browse(ids)` creates a bound view without reading the store; ids are preserved in caller order. `ids` MUST be positive integers; non-positive ids fail with `IllegalArgumentException`.
4. `create(values)` creates a record using existing ORM validation, defaults, computes, constraints and ACL, returns a single-record `T` bound to the new id. It MUST enter the same CRUD override entry point as existing dispatchers when a model declares a `create` override, and use `Env.create` otherwise (`JDM-RS-002`).
5. `search(domain)` and `search(Query)` return a recordset bound to all matching ids in result order; an empty result is a valid empty recordset, not `null`. They MUST honour existing CRUD `search` overrides through the same entry points used by `MethodDispatcher` / `WebClientProtocol`.
6. Typed operations MUST NOT bypass ACL, field groups, record rules, or pinning; every read and write goes through `Env` (`Env.java:617-665`, `Env.java:736-813`).
7. `searchRead`/`readGroup`/`nameSearch` route through the same CRUD override chains and keyword maps as the RPC dispatchers, with `List<Object> domain` and `Query` overloads; they return copied row maps and raise `IllegalArgumentException` when an override returns a malformed result.

### 3.2 Recordset base API

```java
public abstract class Record<T extends Record<T>> implements Iterable<T> {
    public final Env env();
    public final List<Integer> ids();          // immutable snapshot
    public final int id();                     // exactly one id, else IllegalStateException
    public final int count();
    public final boolean isEmpty();

    public final <F> F get(Field<F> field);    // first record; null on empty
    public final <F> F getRaw(Field<F> field); // bypasses CRUD read overrides
    public final <F> void set(Field<F> field, F value); // all records
    public final void write(Map<String, Object> values) throws Exception;
    public final boolean unlink() throws Exception;
    public final List<Map<String, Object>> read(String... fields) throws Exception;
    public final List<Map<String, Object>> nameGet() throws Exception;
    public final <R extends Record<R>> void setMany2one(Field<Integer> field, R record) throws Exception;
    public final <R extends Record<R>> void setRelated(Field<List<Integer>> field, R records) throws Exception;

    public final Object call(String method, Object... args) throws Exception;
    protected final Object invokeSuper(Object... args) throws Exception;

    @Override public final Iterator<T> iterator();
}
```

Rules (`JDM-RS-003`):

1. `ids()` returns an immutable list snapshot; the recordset itself is immutable. `count()` and `isEmpty()` agree with `ids()`.
2. `id()` requires exactly one id and follows Odoo `ensure_one` semantics; multi-record and empty recordsets throw `IllegalStateException`.
3. `get(field)` reads the first record of the recordset; an empty recordset returns `null` (consistent with `Call.get` at `Call.java:41-44`). Before returning, the raw `Env` value is converted to the descriptor's `T` according to the §2.3 table. `get` reads through the CRUD `read` override chain, but when a read override is active for the model it bypasses the chain and reads directly through `Env` to prevent recursion; `getRaw(field)` always bypasses overrides.
4. `set(field, value)` writes all ids in the recordset in one `Env.write` operation; an empty recordset is a no-op. Input coercion is delegated to existing `Env`/`Values` rules; passing a relation a single `Integer` instead of `List<Integer>` for `One2many`/`Many2many` is an error.
5. `iterator()` yields one bound `T` per id in `ids()` order, each with a single-element id list. Empty recordsets iterate zero times. It does not reload the list lazily.
6. `call(method, args)` delegates to `env.invoke(modelName, ids, method, args)`, preserving ACL, `MethodKind` dispatch, RPC parity and method-chain semantics; it is the typed entry point to the full layer chain.
7. `invokeSuper(args)` is available only while this recordset is executing as a registered method layer; otherwise it throws `IllegalStateException` (§4.2).
8. Java-to-`FieldType` conversions are exactly the table in §2.3. `JSON` values stay as `Object`; all other values are the concrete types listed there. A runtime value that cannot be converted is a programming error and raises `IllegalArgumentException` or `ClassCastException` explicitly, never silently coerced to `null`.

### 3.3 Usage example

```java
Env env = new Env(registry, store);
ModelSet<DemoOrder> orders = env.of(DemoOrder.class);

DemoOrder order = orders.create(Map.of("name", "SO-1"));
order.action_double_qty();                      // direct Java call (see §4.2)
Object result = order.call("action_double_qty"); // full method-layer dispatch

for (DemoOrder one : orders.search(List.of(List.of("qty", ">", 0)))) {
    Integer qty = one.get(DemoOrder.qty);
    one.set(DemoOrder.qty, qty == null ? 1 : qty + 1);
}
```

There is no `Registry.create(...)` or `try (Env ...)`: `Env` is not `AutoCloseable`, and the Registry is an immutable generation obtained from `Registry.compose` / `RegistryManager`.

---

### 3.4 Typed parity operations (implemented, Phase 2)

`Record<T>` and `ModelSet<T>` expose the Phase 2 parity surface in addition to
the base API above (requirement mapping in §9):

- `Record<T>`: `ensureOne()` (same singleton rule as `id()`), `exists()`,
  `filtered(Predicate<T>)`, `filteredDomain(List<Object>)`,
  `mapped(Field<F>)` (collects one field value per record; relational fields
  flatten to ids), `sorted(String order)`, `union`/`subtract`/`intersect`,
  `copy()`/`copy(Map<String,Object>)`, `fetch(String... fields)`,
  `callKw(method, args, kw)`, `set(Field<?>, Command)`, `write(Map)`,
  `unlink()`, `read(String...)`, `nameGet()`, `getDate`/`setDate`,
  `getInstant`/`setInstant`, `getReference`/`setReference`.
- `ModelSet<T>`: `create(List<Map<String,Object>>)` (atomic batch),
  `copy(List<Integer>[, Map])`, `defaultGet([List<String>])`,
  `nameCreate(String)`, `fieldsGet()`, `callKw`, `onchange(Map<String,Object>
  values, String fieldName)`, `searchFetch(List<Object>|Query, String...)`;
  computed fields declare write-back with `Field.inverseMethod(String)` and
  `@Onchange({"field", ...})` methods use the ORM onchange core (§2.13).
- `Command` factories: `create(Map)`, `update(id, Map)`, `delete(id)`,
  `unlink(id)`, `link(ids...|List|Record)`, `clear()`,
  `set(ids...|List|Record)`, and `from(tuple)`; code constants
  `CREATE=0`, `UPDATE=1`, `DELETE=2`, `UNLINK=3`, `LINK=4`, `CLEAR=5`,
  `SET=6`.
- Typed method parameters and `@Kwargs`: a typed `Record<C>` parameter accepts a
  single id, a list of ids or a same-Env record; a typed `ModelSet<C>` parameter
  accepts `null`, a same-Env typed ModelSet or a same-Env typed Record (bare ids
  are rejected); a trailing `@Kwargs Map<String,Object>` receives named
  arguments through `callKw`/RPC, while non-empty kwargs on methods without
  `@Kwargs` raise an explicit error.
- `copy` semantics: stored fields are copied per `Field.copy`, `id` and audit
  fields are skipped, o2m children are copied with their inverse link pointing
  to the new parent, `_inherits` delegates are copied, defaults override copied
  values, and any failure aborts the whole transaction (no partial copies).
- Remaining parity work is still open: Phase 3 (full domain operator matrix,
  `read_group` granularity/`__range`, arbitrary path depth, custom search
  methods) and the remaining Phase 4 items (audit stamping, unique constraint
  enforcement/JDBC concurrency, schema closure and the compatibility audit) are
  documented as open in §9. Computed-field `inverseMethod` and ORM
  onchange/`@Onchange` are implemented and verified.

## 4. Method Extension

### 4.1 Java `extends` versus `_inherit` extension

| Mechanism | Scope | Meaning |
| :--- | :--- | :--- |
| Java `extends` | Compile time, one parent | Type reuse and Java method inheritance; does not define an Odoo extension |
| `static _inherit = "target"` | Registry composition | In-place model extension: additive fields and method layers on `target` |
| Java `super.method()` | Java dispatch only | Calls the Java parent body directly; bypasses Registry layers |
| `invokeSuper(args)` | Registry method chain | Delegates to the previous layer of the composed model (`Call.invokeSuper`, `Call.java:100-109`) |
| `record.call(...)` / `env.invoke` / RPC | Registry method chain | Starts at the outermost layer and traverses all addon layers |

Consequences (`JDM-EXT-001`):

1. An extension class (declaring static `_inherit` without its own `_name`, or a `_name` contained in `_inherit`) may extend `Record` directly or extend the target model class for Java-level reuse of helpers and static descriptors, but the Registry extension target is always `_inherit`'s target. There is no requirement that the extension class be a Java subclass of the target model class.
2. Because Java has single inheritance and cannot retroactively change a loaded class's parent, multiple addons extending the same model are composed by Registry method layers, not by Java `extends`.
3. `super.method()` and `@Override` are Java conveniences only. An extension that calls `super.method()` bypasses other addon layers and is not a valid substitute for `invokeSuper`; the specification and docs MUST state this boundary.
4. `invokeSuper` only works while a record is being executed through a registered layer. During a direct Java call no layer context exists and `invokeSuper` throws; use `call(...)` or `env.invoke(...)` when super delegation must run.
5. `@Override` is legal only when the extension class actually extends a Java parent declaring that method; it has no effect on Registry ordering.

### 4.2 Direct Java call versus layer call

| Call form | Runs | `invokeSuper` | Other addons' extensions | ACL / CRUD parity |
| :--- | :--- | :--- | :--- | :--- |
| `order.action_double_qty()` | The Java method body of the concrete class only | Not available | No | `get`/`set` still go through `Env` ACL |
| `order.call("action_double_qty", args)` | Outermost registered layer | Yes | Yes | Yes |
| `env.invoke("demo.order", ids, "action_double_qty", args)` | Outermost registered layer | Yes | Yes | Yes |
| JSON-RPC / web dataset / controller | Outermost registered layer | Yes | Yes | Yes |

The direct Java call is intentionally a plain Java invocation: no bytecode generation or runtime proxies are introduced, so the JVM cannot intercept it. Developers needing Odoo-style dynamic dispatch MUST use `call(...)`, `env.invoke(...)`, RPC, or controllers. Typed `create`/`search`/`set`/`get` still use `Env` and include CRUD override parity (§3.1).

### 4.3 Layer order and multi-addon execution (`JDM-EXT-002`)

The order is the existing Registry order, with no new ordering rules:

1. Modules are processed in dependency installation order by `ModuleManager.defsFor` (`ModuleManager.java:436-461`). For each module, its `ModelDef` contributions are appended to the generation.
2. Within one addon, existing contributions from `AddonCode.models()`, `extensions()` and `methods()` are processed first (unchanged). Java model-class contributions follow in the order returned by `AddonCode.modelClasses()`, then `manifest.toml` `model_classes` entries.
3. Each Java class is emitted as its own contribution in declaration-list order. Multiple extension classes in the same addon that define the same method therefore form a chain in list order; the later class is outer and its `invokeSuper()` reaches the earlier class. (Merging all method specs of one model into one builder, as the legacy `defsFor` loop does for `MethodSpec`, would overwrite same-named layers and MUST NOT be used across Java classes.)
4. `Registry.apply` appends same-named methods to the end of the composed model's method list (`Registry.java`); invocation starts at the last layer. `invokeSuper` moves to the previous layer; the bottom layer's `invokeSuper` reaches `env.invokeBase` only for base CRUD names (`Call.java:105-108`), otherwise throws "no super layer".
5. If addon B and addon C both extend `demo.order` and B is installed before C, the chain for `action_confirm` is `[base, B, C]`; invoking starts at C, C's `invokeSuper` runs B, B's `invokeSuper` runs base. Java `extends` never changes this order.
6. Uninstall withdraws only the addon's own contributions (`ownedModels` includes new-model declarations (`_name`) and not extension targets, `ModuleManager.java:333-340`); target model records survive extension uninstall, matching `ADDON-EXTENSION.md` §3.

### 4.4 Compatibility with `MethodKind`, `MethodSpec`, RPC and controllers

- The compiler emits `AddonCode.MethodSpec` entries with `RECORD` or `MODEL` (`MethodKind.java`) and an adapter implementing the existing `jodoo.core.meta.Method` interface. `MethodSpec` validation and CRUD-name kind rejection remain in force (`AddonCode.java:133-142`).
- `Model.invoke` (`Model.java:52-64`), `Call`/`CallContext`, `MethodDispatcher`, `WebClientProtocol`, and `AddonRouter` are unchanged. Static `MODEL` methods consume no id list and no `self` reads; instance `RECORD` methods require a non-empty recordset; declared kinds travel through the existing `Layer` mechanism.
- RPC callers see the Java method under its Java method name with the same argument list contract minus the injected `Env`; controllers and view buttons calling `env.invoke` work unchanged. No new protocol fields or dispatch tables are added.
- The `AddonCode.MethodSpec` validated name regex and method kind rules apply to Java methods; invalid names, overloads and static CRUD declarations fail activation before generation publication, while public instance CRUD overrides compile as `UNDECLARED` layers (§2.9).

---

## 5. Metadata Integration

### 5.1 Java class to IR conversion (`JDM-META-001`)

For each explicitly declared class, `ModelClassCompiler` performs:

| Source | Intermediate record | IR contribution |
| :--- | :--- | :--- |
| `static _name = "demo.order"` class | `AddonCode.ModelSpec(name, recName, fields, abstractModel, inherit)` | `ModelDef.define(module, name)` with fields, `recName`, mixin flag, parents |
| `static _inherit = "demo.order"` extension class | `AddonCode.ExtensionSpec(target, recName, fields, constraints)` | `ModelDef.extendFor(module, target)` with additive fields and constraints |
| static `Field<T>` on class | `FieldDef.of(fieldName, type)` applying descriptor modifiers | element of the `ModelSpec`/`ExtensionSpec` field list |
| public instance/static method | `AddonCode.MethodSpec(model, methodName, adapter, RECORD or MODEL)` | method layer on `ModelDef` extension |
| public instance CRUD base method | `AddonCode.MethodSpec(model, name, adapter, UNDECLARED)` | CRUD override layer on `ModelDef` extension |
| `@Constraint` method | `Constraint(fields, methodName)` | `ModelDef.constraint(...)` on the owning model or extension |
| `_inherits = Map.of("model", "field")` | `ModelDef.delegates` map | `ModelDef.inherits(model, field)` on the owning model or extension |
| `Field.computeMethod(name, deps...)` (value or void) | `FieldDef.computeMethod` + `computeVoid` + `depends` | `FieldDef.Builder.computeMethod(...)`/`computeVoid(...)` in the field list |
| static flags (`_transient`, `_immutable`, `_rec_names_search`, limits) | `ModelDef.Builder` flags (`transientModel`, `immutable`, `recNamesSearch`, limits) | same `ModelDef` metadata and runtime flags |
| declaration origin | `ModelDef.annotations` (`annotation`, `java_class`) + `ModelDef.annotationSources` | `Model.annotations` / `Model.annotationSources` merged into `ModelIntrospector`/schema metadata |
| `private`/`protected`/helper members | none | nothing |

`FieldDef` and `ModelDef` are never subclassed. No new IR type is introduced.

### 5.2 Explicit discovery (`JDM-META-001`)

Model classes are discovered only from explicit declarations (`JDM-META-001`, no classpath scanning):

1. `AddonCode` gains one default method:
   ```java
   default List<Class<? extends Record<?>>> modelClasses() { return List.of(); }
   ```
   The returned list is ordered and is the programmatic declaration for addons that already implement `AddonCode`.
2. `manifest.toml` gains an optional ordered string list `model_classes = ["jodoo.addons.demo.models.DemoOrder", ...]` for addons without an `AddonCode` class. Class names use the same validation pattern as the existing `code` key (`AddonPackage.CLASS_NAME`).
3. `AddonPackage.modelClasses(addon)` loads classes explicitly with `Class.forName` (same mechanism as `AddonPackage.code`, `AddonPackage.java:491-499`). It does not scan jars, directories, or annotations on unlisted classes. The combined list is `AddonCode.modelClasses()` order followed by manifest `model_classes` order; duplicate classes or duplicate targets are rejected.
4. Each loaded class MUST extend `Record`, be concrete and have a public no-arg constructor; missing `_name`/`_inherit`, non-static or malformed attributes, invalid model/field name, or missing class fails module activation with a clear error. These checks run while `ModuleManager.defsFor` builds the candidate definitions, before `RegistryManager` publishes a generation, so the existing install/upgrade rollback path handles failures.
5. Non-Java addons continue to use `ModelSpec`/`ExtensionSpec`/`MethodSpec` directly; nothing requires a model class, and runtime/meta-model dynamic definitions remain untouched.

### 5.3 Registry generations and lifecycle (`JDM-META-002`)

- All model-class contributions are ordinary module definitions consumed by the existing `ModuleManager.defsFor` and published by `RegistryManager` as one immutable `Registry` generation. `Registry.compose` / `composeIncremental` (`Registry.java:130-170`) are unchanged.
- A bound `Record`/`ModelSet` holds its `Env`, hence its pinned Registry generation; reinstalling/uninstalling an addon never mutates an in-flight recordset (invariant 10).
- `ownedModels` (`ModuleManager.java:333-340`) MUST include Java new-model names (from compiled `ModelSpec`s) so uninstall cleanup behaves like existing `ModelSpec` models; extension targets are never added.
- Method adapter class names and method bodies are never serialized into `ModelDef` / `ir.model*`. `DeclarativeModelDefCodec` (`DeclarativeModelDefCodec.java:24-28`) continues to encode only declarative metadata and drop method layers; follower nodes load the same compiled Java classes from their addon classpath as they already do for `AddonCode`.
- `MetaModelMutations` and `DeclarativeModelDefCodec` see only `ModelDef`/`FieldDef`/`Constraint`; Java model classes add no new meta-model records. Declaration metadata is carried as inert `ModelDef.annotations` map entries (exposed by `ModelIntrospector.models` / `ModelApiSchema`); compute method names and method bodies are not serialized into `ir.model*` or `DeclarativeModelDefCodec` metadata.

### 5.4 Coexistence with existing declaration forms

| Form | Status after MVP | Path |
| :--- | :--- | :--- |
| Static-declared Java model classes | New default developer surface | compiler → `ModelSpec`/`ExtensionSpec`/`MethodSpec` → `ModelDef` |
| `AddonCode.models()` / `extensions()` / `methods()` | Unchanged | existing `defsFor` consumption |
| `AddonCode.ModelSpec` JSON/declarative modules | Unchanged | existing `ModuleSpec` / `ModuleManifest` |
| `ModelDef.define/extend/mixin/inherit` builder | Unchanged | dynamic models, `/admin`, AI, programmatic callers |
| `ir.model*` / `MetaModelMutations` / `MetaModelCodec` | Unchanged | declarative meta-model editing |
| `RegistrySync` / `DeclarativeModelDefCodec` | Unchanged | declarative `ModelDef` replication; Java methods remain local code |
| Webclient/JSON-RPC payloads | Unchanged | existing `fields_get` introspection from `ModelDef` |

---

## 6. Compatibility and Constraints

### 6.1 Compatibility requirements

1. **No second Registry, no second dispatch.** Only `Registry.compose` produces models; only `Model.invoke`/`Call` resolve method layers; only `Env` touches the store. The new code adds a compiler, descriptor/recordset facade types, one `Env` overload and explicit discovery hooks.
2. **No changes to `ModelDef`, `FieldDef`, `Method`, `MethodKind`, `Call`, `Registry`, `RegistryManager`, `MetaModelMutations`, `DeclarativeModelDefCodec`, `RPC` or `WebClientProtocol` semantics.** Existing-type additions are limited to additive metadata and APIs: `AddonCode.modelClasses()`, `AddonPackage.modelClasses(...)`, `Env.of(Class)`/`recordExists`, `FieldDef.computeMethod`/`computeVoid`/`isComputed()`, `ModelDef.annotations`/`annotationSources`/`Builder.annotation(...)`/`Builder.annotationSource(...)`, `Model.annotations`/`annotationSources`, `ModelIntrospector` metadata keys, `Record.getMany2one`/`related`/`write`/`unlink`/`read`/`getRaw`/`nameGet`/`setMany2one`/`setRelated`, `ModelSet.searchCount`/`searchRead`/`readGroup`/`nameSearch`/`read`/`write`/`unlink`/`nameGet`, `Env`'s read-override re-entrancy guard, the `jdm_model_schema` RPC/webclient method, and the existing `ModuleManager.defsFor` / `ownedModels` integration points.
3. **Pure JDK 17 and no code generation.** Only `java.lang.reflect` on explicitly listed classes and public members, the same mechanism used by `AddonPackage.code` (`AddonPackage.java:491-499`). No `JavaCompiler`, no bytecode generation, no third-party library, no new runtime thread or service.
4. **WASM and browser impact is zero.** Model classes are server-side compiled Java only; the browser WASM kernel (`host/WasmBuild.java` → `addons/web/static/wasm`) and the JS client never load them. No new JS/CSS/XML assets, routes, or webclient payload keys are introduced.
5. **Hostile inputs fail cleanly.** Missing, non-static, null or wrong-typed static model attributes, invalid flag values, missing classes, non-`Record` classes, classes declaring neither `_name` nor `_inherit`, overloaded action methods, static CRUD declarations, invalid compute methods, wrong argument types and unbound `invokeSuper` produce explicit `IllegalArgumentException` / `IllegalStateException` errors; no `NullPointerException` or silent fallback.
6. **Existing tests and behavior stay green.** All existing `AddonCode` models/methods, dynamic model tests, meta-model codecs, registry sync and addon extension tests MUST pass unchanged after integration.

### 6.2 Known boundaries of the MVP

- Direct Java method calls do not traverse Registry layers and cannot use `invokeSuper` (§4.2); use `call(...)`/`env.invoke(...)`/RPC for extension-aware dispatch.
- Java compute methods are public instance no-argument methods declared on the model class or inherited from a non-model Java superclass; they either return the computed value (with a return type compatible with the field) or return `void` and assign through `Record.set`/`Record.setRelated`. Void stored computes batch per flush; void non-stored computes batch per `Env.read`/`searchRead` batch (once per column for all selected ids); value-returning computes run per id. A value-returning or non-stored method runs with the recordset it receives (one id), while a void method receives the whole batch and may iterate `this`.
- Java compute method names and bodies, like all method layers, are not serialized into `DeclarativeModelDefCodec` / `MetaModelCodec`; follower nodes must load the same Java classes from their addon classpath.
- Extension classes accept additive model attributes except `_abstract`; `_abstract` is valid only on a new-model declaration. `_log_access` and `_sql_constraints` remain metadata (audit stamping and constraint enforcement are still open Phase 4 work).
- `ModelApiSchema` documents the composed Registry metadata as a JSON-friendly map/string with `kind`/`json_schema_dialect` and embeds standard JSON Schema payload schemas (`json_schema`, carrying `$schema`). Schema metadata is exposed only through the Java API and the `jdm_model_schema` RPC method, with no dedicated admin route. It is not an OpenAPI endpoint server and does not add a second meta-model store.
- Controller, server-action and AI-contribution declarations remain on `AddonCode` rather than model-class declarations.
- Odoo ORM parity Phases 1–2 (declaration/descriptor parity and typed recordset/CRUD/x2many/method adaptation) plus `JDM-PARITY-FIELD-006` (`inverseMethod`) and `JDM-PARITY-ONCHANGE-001` (ORM onchange core, typed `onchange` and `@Onchange`) are implemented and verified (§2.13, §3.4). Remaining parity gaps — Phase 3 domain/granularity/path/search operators and the remaining Phase 4 items (audit stamping, unique constraint enforcement with JDBC concurrency, schema closure and compatibility audit) — are catalogued as `JDM-PARITY-*` requirements in §9 and are not implemented or verified.

---

## 7. Requirements Index

The `JDM-PARITY-*` requirements of the Odoo ORM parity plan are indexed separately in §9.5.

| ID | Requirement |
| :--- | :--- |
| `JDM-NAMING-001` | The developer base class and declared model names MUST NOT share a Java simple name; MVP resolves this as `jodoo.core.orm.Record<T>` plus static-declared model classes (`ModelAttributes`, `SqlConstraint`) (§P3). |
| `JDM-API-001` | Model classes declaring static `_name` MUST compile to existing `AddonCode.ModelSpec` contributions and `FieldDef` fields; class state is not persisted. |
| `JDM-API-002` | Classes declaring static `_inherit` without their own `_name` MUST compile to `AddonCode.ExtensionSpec` plus method layers on the target; they do not own the target model. |
| `JDM-API-003` | Model classes MUST declare Odoo-style static `_name` (`String`), `_inherit` (`String`/`String[]`) and `_inherits` (`Map<String,String>`) attributes, compile new models, extensions, prototype parents, mixins and delegate links from them, and reject missing, non-static, null, wrong-typed, duplicate, conflicting or malformed declarations before publication. |
| `JDM-FIELD-001` | `Field<T>` declarations MUST be static immutable descriptors named by their Java identifier; names are validated by `FieldDef`. |
| `JDM-FIELD-002` | Descriptor factories and values MUST follow the §2.3 Java/`FieldType` mapping; descriptors carry no business data and create no Registry entries themselves. |
| `JDM-METHOD-001` | Public instance methods MUST be `RECORD` layers and public static methods `MODEL` layers with injected `Env`; helpers, Object methods and methods inherited from model Java parents (classes declaring static `_name` or `_inherit`) are excluded while public instance methods from non-model Java superclasses (including compute methods) are included; overloads and static CRUD-base declarations are rejected. |
| `JDM-COMPUTE-001` | `Field.computeMethod(name, depends...)` MUST compile to `FieldDef.computeMethod`, require a public instance no-arg value-returning or void method on the class or a non-model Java superclass with a field-compatible return type, evaluate stored computes in flush rank order and non-stored computes on read (void computes batched), and expose compute metadata (`compute_method`, `compute_void`). |
| `JDM-COMPUTE-002` | `@depends` on a public instance no-arg compute method MUST validate and merge its dependency paths (including dotted paths and extension overrides) into every bound field's `depends` metadata, reject empty, invalid, duplicate, private, static, parameterized, CRUD-base and unbound declarations before publication, and reuse existing compute triggers, rank ordering, propagation and cycle detection. |
| `JDM-RELATION-001` | Relation descriptors MUST retain the comodel class; `Record.getMany2one` MUST return the typed comodel record or null and `Record.related` MUST return a typed comodel recordset for many2one/one2many/many2many while non-relation fields fail explicitly; linked ids MUST exist. |
| `JDM-CRUD-001` | Public instance model methods named in `CrudMethods.BASE` (including camelCase aliases) MUST compile as `UNDECLARED` CRUD override layers entered through `CrudMethods.invoke`, with `invokeSuper`/`superWith` reaching the base ORM; static declarations and invalid parameter counts, parameter types or return types MUST be rejected before publication, and active `read` overrides MUST NOT recurse through typed getters. |
| `JDM-MODEL-ATTR-001` | Model classes MUST expose static `_transient`, `_transient_max_hours`, `_transient_max_count`, `_immutable` and `_rec_names_search`, compile them to `ModelDef` flags, apply existing runtime behaviors, and reject invalid or incompatible flag values before publication. |
| `JDM-SCHEMA-001` | `ModelApiSchema` MUST generate JSON-friendly model API documents (fields, methods, constraints, relations, flags, annotations, standard JSON Schema payloads) from the Registry, expose per-model documents through `jdm_model_schema`, and reject unknown models; declaration origin/class metadata and all declaration sources MUST appear in `ModelIntrospector.models` and schema output. |
| `JDM-METHOD-002` | Java methods MUST be registered through existing `MethodSpec`/`Method`/`Call`/`Model.invoke` dispatch; RPC, controllers and declared `MethodKind` semantics remain unchanged. |
| `JDM-RS-001` | `env.of(Class)` MUST return a `ModelSet` bound to that `Env` (same identity, ACL and pinned generation), accept only classes declaring static `_name` that are present in the current registry, and reject extension-only classes. |
| `JDM-RS-002` | `browse`/`create`/`search`/`get`/`set`/iteration MUST expose the §3 API, coerce values per §2.3, and honour ACL plus existing CRUD override entry points. |
| `JDM-EXT-001` | `invokeSuper` MUST delegate only to `Call.invokeSuper` and only during layer dispatch; Java `super` and direct calls MUST be documented as non-layer operations. |
| `JDM-EXT-002` | Multi-addon execution order MUST be the existing module topological order followed by per-addon contribution order, with each Java class emitted as an ordered contribution; uninstall withdraws only that addon's layers and owned models. |
| `JDM-META-001` | Discovery MUST be explicit via `AddonCode.modelClasses()` and/or `manifest.toml model_classes`; no classpath scanning; validation failures occur before generation publication. |
| `JDM-META-002` | All contributions MUST enter the existing `ModelDef` → `Registry` generation pipeline; in-flight `Env` pinning, uninstall cleanup and `DeclarativeModelDefCodec` behavior stay unchanged. |
| `JDM-CONSTRAINT-001` | Public instance methods annotated `@Constraint` MUST compile to `ModelDef` constraints plus `RECORD` layers, reject invalid declarations before publication, and enforce through the existing constraint flush with rollback. |
| `JDM-INHERITS-001` | Static `_inherits` `Map<String,String>` entries MUST compile to `ModelDef` delegation links, reject invalid declarations before publication, and expose delegate fields as proxy fields read/written through the link. |
| `JDM-FIX-COMPUTE-001` | Void Java compute methods MUST assign via `Record.set`, batch once per flush for stored fields, evaluate non-stored fields on read, recompute multi-level dependencies in rank order, and support extension overrides through `invokeSuper`. |
| `JDM-FIX-CRUD-001` | All ten CRUD base methods MUST be overridable through the Java layer chain (with camelCase aliases), typed `Record`/`ModelSet` accessors (including `searchRead`/`readGroup`/`nameSearch`, `getRaw`) MUST route through the CRUD chains or fall back to `Env` when a model declares no override, three- and four-parameter `name_search` overrides MUST accept either call arity, stacked extension CRUD layers MUST compose, and invalid CRUD parameter counts, parameter types and return types MUST fail compilation. |
| `JDM-FIX-REL-001` | Typed relation accessors MUST reject missing comodel ids and typed relation write helpers MUST enforce same-Env and comodel identity while supporting set and clear. |
| `JDM-FIX-SCHEMA-001` | Schema metadata MUST declare `json_schema_dialect` (not a top-level `$schema`), embed standard JSON Schema payloads whose `json_schema` carries `$schema`, and expose every contributing declaration source in `annotation_sources`. |
| `JDM-FIX-REENTRY-001` | Typed reads MUST bypass active CRUD `read` overrides without recursion, `Record.getRaw` MUST bypass overrides, `ModelSet` MUST expose `searchRead`/`readGroup`/`nameSearch` through the CRUD chains, non-stored void computes MUST batch once per read batch, and compute methods inherited from non-model Java superclasses (public or package-private) MUST compile and run. |
| `JDM-FIX-SIGNATURE-001` | CRUD overrides MUST validate parameter types and return types at compile time, and value-returning compute methods MUST validate their return type against the field type at compile time. |
| `JDM-FIX-ADMIN-001` | Schema metadata documents MUST declare `json_schema_dialect` while only embedded `json_schema` payloads use `$schema`, and the admin surface MUST NOT expose a JDM page route or a `jdm_schema` action. |
| `JDM-COMPAT-001` | Existing `AddonCode` APIs, `ModelDef` builder, dynamic models, `MetaModelMutations`, `DeclarativeModelDefCodec`, `RegistrySync`, RPC and webclient contracts MUST remain source- and behavior-compatible. |
| `JDM-COMPAT-002` | The implementation MUST use only pure JDK 17 APIs and explicit reflection, add no codegen or third-party dependency, and leave browser WASM/JS assets unaffected. |

---

## 8. Verification Record

1. Implemented `features/developer_model_api.feature` with 31 Gherkin scenarios mapping one-to-one to the 31 `JDM-*` requirements, and `test/jodoo/core/bdd/DeveloperModelApiBddTest.java` (31 test cases) registered in `TestSuite.CLASSES`.
2. Implemented a test fixture addon under `test/fixtures/addons/model_api_demo/` with a `manifest.toml` `model_classes` list, static `_name`/`_inherit` model classes, prototype inheritance, mixin, `_inherits` delegation (`DemoLead`), constraint examples, Java compute methods (`DemoOrder._compute_total`, void `_compute_summary`/`_compute_summary_live` with a batch call counter), inherited parent compute methods (`DemoParentOrder` extending public non-model `ParentComputeBase` and `DemoPackageParentOrder` extending package-private `PackageParentComputeBase`), model-class CRUD overrides (`DemoNote`, whose read override calls typed getters; `DemoNameThree` with a three-parameter `name_search` override), typed relations (`partner_id`, `line_ids`, `tag_ids`) and model flags (`DemoAppendOnly` immutable/recNamesSearch, `DemoWizard` transient limits), plus additional fixture addons `model_api_ext` (multi-addon top layer), `model_api_partner_ext` (extension of existing `res.partner`), `model_api_crud_demo` (CRUD overrides via `AddonCode`), `model_api_code_demo` (`AddonCode.modelClasses()` discovery) and `model_api_bad` (deliberately invalid class for activation rollback).
3. Covered: static-declaration-to-IR mapping, field descriptor mapping and invalid names, method kind detection and RPC parity, model-class constraints and rollback, `_inherits` delegation through proxy fields, typed recordset CRUD and iteration, `invokeSuper` through layers and direct-call boundary, Java compute methods (stored flush, non-stored read, void batch self-assignment, multi-level chains and extension compute overrides), typed relation accessors and existence validation plus typed relation write helpers, all ten model-class CRUD overrides through `Record`/`ModelSet` accessors (including `searchRead`/`readGroup`/`nameSearch`), pass-through fallbacks on models without overrides, three- and four-parameter `name_search` overrides and stacked extension layers, CRUD signature (arity/parameter/return type) validation, read-override re-entrancy and `getRaw`, inherited parent compute methods from public and package-private non-model superclasses, non-stored void compute batching, static model flags and vacuum/immutability/name_search behavior, schema generation (`json_schema_dialect`, `json_schema`, `annotation_sources`) over Java/RPC with the removed admin JDM page route and `jdm_schema` action rejected, generation pinning and uninstall, explicit discovery (no `modelClasses`/manifest entries means no models), and compatibility with existing `AddonCode` / dynamic models.
4. Full gate: `./run-tests.sh` → all Java suites PASS / 186 JS PASS / 0 FAIL.
5. Parity Phases 1–2: `features/developer_model_api_parity.feature` scenarios map 1:1 to `DeveloperModelApiParityBddTest.java` (registered in `TestSuite.CLASSES`); fixture addons `test/fixtures/addons/model_api_parity/`, `model_api_parity_ext/`, `model_api_parity_conflict/` and `model_api_parity_bad/` cover valid declarations, additive extension, conflict rollback (unchanged generation) and invalid order activation failure; full `./run-tests.sh` PASS.
6. Parity Phase 4 slice (`JDM-PARITY-FIELD-006`, `JDM-PARITY-ONCHANGE-001`): `features/developer_model_api_parity.feature` adds the inverse write-back and onchange scenarios with 1:1 cases in `DeveloperModelApiParityBddTest.java` and fixtures `ParityInverse`, `ParityOnchangeTyped`, `ParityOnchangeLayer` and `ParityOnchangeTypedExt`; coverage includes inverse validation/rollback/re-entry/ACL/metadata/codec round-trip, deterministic `@Onchange` staging and layered `invokeSuper`, legacy onchange composition, ACL input/output filtering, no persistence/automation side effects, generation pinning and parity of the ORM core with the web shell; full `./run-tests.sh` PASS.
7. `JDM-COMPUTE-002` (`@depends`): `features/developer_model_api.feature` adds scenario `JDM-COMPUTE-002` mapped 1:1 to `DeveloperModelApiBddTest.dependsAnnotationDeclaresComputeDependencies`, with fixtures `DemoDepends` (`model_api_demo`) and `ComputeDependsExt` (`model_api_compute_ext`); coverage includes annotation metadata/triggers/rank, stored and non-stored and void computes, dotted cross-model recompute, extension override merging and invalid/unbound/unknown/self/cyclic declaration failures; full `./run-tests.sh` PASS.
8. `JDM-API-003` (static `_inherit`/`_inherits`): `features/developer_model_api.feature` adds scenario `JDM-API-003` mapped 1:1 to `DeveloperModelApiBddTest.modelClassStaticInheritAndInheritsAttributes`, with fixture addons `test/fixtures/addons/model_api_attr/` (`AttrChild` with `String[] _inherit` and mixin, `AttrLead` with `Map _inherits`) and `model_api_attr_ext/` (`AttrChildExt` pure `_inherit` extension, `AttrChildModelExt` `_name` + self `_inherit` extension); coverage includes prototype parents, mixins, extensions, delegate proxy read/write, cross-addon layers and uninstall withdrawal, plus compile failures for missing declarations, non-static, null, wrong-typed, empty, invalid, duplicate and conflicting declarations; full `./run-tests.sh` PASS.

### Resolved decisions

1. Naming resolution accepted (`jodoo.core.orm.Record<T>` base + static `_name`/`_inherit` model declarations, §P3).
2. Public instance CRUD-base methods on model classes compile as `UNDECLARED` layers and delegate through `invokeSuper`/`superWith` to `CrudMethods.invokeBase`; static CRUD declarations are rejected (§2.9).
3. Java compute methods (value-returning and void self-assigning), typed relation accessors and write helpers, static model flags, model-class constraints, `_inherits` delegation and schema generation are implemented (§2.6–§2.12); direct Java calls still bypass layers, while compute methods support both returning values and writing their own field through `set` inside compute frames.
4. Read overrides are re-entrancy safe through an `Env` depth guard and `Record.getRaw`; CRUD/compound signature and parent-class compute resolution are validated at compilation; non-stored void computes batch per read; schema metadata uses `json_schema_dialect` while `json_schema` remains a standard JSON Schema and no admin JDM page route is exposed (§2.8–§2.12, §3).
5. Model classes declare Odoo-style static `_name` (`String`), `_inherit` (`String`/`String[]`) and `_inherits` (`Map<String,String>`) attributes; `@Model`/`@Inherit` annotation classes were removed rather than kept as aliases, and missing, malformed or conflicting declarations fail activation (§2.2, §2.7 `JDM-API-003`).

---

## 9. Odoo ORM Parity

**Status:** Phases 1 and 2 are implemented and verified, together with the Phase 4 requirements `JDM-PARITY-FIELD-006` and `JDM-PARITY-ONCHANGE-001`. Phase 1 covers `JDM-PARITY-DECL-001/002/003/006/007` and `JDM-PARITY-FIELD-002/003/005/008`; Phase 2 covers `JDM-PARITY-RS-001..006`, `JDM-PARITY-FIELD-001/004` and `JDM-PARITY-METH-001/002`; the implemented Phase 4 slice covers computed-field `inverseMethod` write-back and ORM-layer onchange with `@Onchange` and typed `ModelSet.onchange`. Their scenarios exist in `features/developer_model_api_parity.feature` with 1:1 BDD cases in `test/jodoo/core/bdd/DeveloperModelApiParityBddTest.java`, fixture addons under `test/fixtures/addons/model_api_parity*/`, and full `./run-tests.sh` PASS. Phase 3 (`JDM-PARITY-QRY-001..003`, `JDM-PARITY-FIELD-007`) and the remaining Phase 4 items (`JDM-PARITY-DECL-004/005`, `JDM-PARITY-SCHEMA-001`, `JDM-PARITY-COMPAT-001/002`) are not implemented or verified. The implemented parity surface is described in §2.13 and §3.4.

**Scope of this section:** the target Java API and runtime semantics required for JDM (`jodoo.core.model` + `jodoo.core.orm`) to be a complete Java-side replacement for the Odoo ORM model and recordset layer, together with the gap register against the current implementation and a phased implementation plan.

### 9.1 Goal and definition of parity

> **A Java addon author can express and operate on every core Odoo ORM model concept through typed JDM APIs, with the same observable semantics, without dropping to raw `Env`/`Map`/`List` calls for routine model work.**

"Complete" means every requirement in §9.5 is implemented and verified. It does NOT mean copying Odoo Python syntax or running Python code. Parity is defined over:

1. **Declarations**: model attributes, inheritance, field descriptors, field modifiers, computed fields, constraints, ordering, audit fields, unique constraints.
2. **Runtime behavior**: CRUD, domains, queries, grouping, x2many write commands, onchange, compute settlement, ondelete, inheritance/`_inherits`, context and multi-company, ACL, transactions and rollback.
3. **Typed ergonomics**: recordset algebra, copy, defaults, name helpers, batch create, metadata introspection, method dispatch and keyword arguments.

Every requirement MUST be implemented as a projection onto the existing `ModelDef`/`FieldDef`/`Method`/`Registry`/`Env`/`Store` stack. No requirement may introduce a second Registry, a second meta-model, a second ORM runtime, or a parallel query engine.

### 9.2 Non-goals and permanent boundaries

The following are permanent boundaries derived from `AGENTS.md` and §6.2. They are not parity gaps and MUST NOT be implemented by violating them:

| Permanent boundary | Consequence for parity |
| :--- | :--- |
| No runtime bytecode generation, dynamic proxies, annotation processors at build time, or runtime Java compilation | Java static declarations/descriptors/methods are compiled by explicit reflection only; no generated model classes |
| No third-party dependencies; pure JDK 17; acyclic package graph (`model` → `meta`; `orm` → `expr`/`meta`/`store`; `web` may depend on `orm`, not the reverse) | No ORM library, no scripting engine, no dependency inversion by introducing an `orm` → `web` dependency |
| No Python interpreter or evaluation of Odoo Python code | `@api.*` decorators map to Java annotations/conventions, never to Python execution |
| Java method bodies are never serialized into the meta-model or `DeclarativeModelDefCodec`/`MetaModelCodec` | Method references stored in metadata (compute/search/default/inverse methods) are local-code references; followers must load the same Java classes |
| Direct Java calls between model methods do not traverse Registry layers and cannot call `invokeSuper` | Extension-aware calls MUST use `call(...)`/`Env.invoke`/RPC; documented, not "fixed" with proxies |
| One meta-model and one dispatch path (`Registry.compose`, `Model.invoke`/`Call`, `Env`, `Store`) | New capabilities extend existing types additively and compose through `ModelDef`/`Env`/`Call` |
| Controllers, server actions, AI contributions, views and menus stay on `AddonCode`/XML declarations, not model-class static attributes | Out of scope for ORM parity |
| No dedicated admin JDM page route or `jdm_schema` action (`JDM-FIX-ADMIN-001`) | Schema remains a Java API plus the existing `jdm_model_schema` RPC method |
| Webclient/RPC payloads remain compatible (`JDM-COMPAT-001`) | New capabilities are additive; changed defaults keep old behavior unless explicitly opted in (§9.5, `JDM-PARITY-COMPAT-001`) |

Out of scope for "ORM parity" (transport/UI concerns, not typed ORM API): view architecture, widgets, controllers, server actions, report rendering, asset pipeline, and presentation-only field attributes whose sole consumer is the Odoo web client (`size`, `trim`, `sanitize`, `widget`). `web_search_read`/`web_read_group`/`formatted_read_group` remain webclient protocol helpers; their underlying ORM capabilities (`search_read`, `read_group` with granularity) are in scope through §9.5.

### 9.3 Odoo-to-Java adaptation rules

Java has no `self`, decorators, dynamic attributes, arbitrary kwargs, or operator-overloaded recordsets. Parity therefore uses these fixed adaptations:

| Odoo ORM concept | JDM Java adaptation |
| :--- | :--- |
| Model class / `_name` | `static _name = "model.name"` class extending `Record<T>` |
| `_inherit` extension | `public static final String/String[] _inherit` on a plain or `_name`-declaring class, or Java class inheritance from a non-model base |
| `_inherits` delegation | `public static final Map<String,String> _inherits = Map.of("model.name", "link_field")` (`JDM-INHERITS-001`) |
| Recordset `self` | `this` inside a `Record<T>` subclass, or a `ModelSet<T>` from `env.of(Class)` |
| `@api.model` | `public static` model method whose first parameter is `Env` |
| `@api.depends` | `@depends({"dep1", ...})` on the public instance compute method (§2.8), `Field.computeMethod("method", "dep1", ...)` / expression `compute(expr, deps...)` |
| `@api.constrains` | `@Constraint({"field", ...})` on a public instance method |
| `@api.onchange` | `@Onchange({"field", ...})` on a public instance method (§9.5 `JDM-PARITY-ONCHANGE-001`) |
| `@api.model_create_multi` / batch `create(vals_list)` | `ModelSet.create(List<Map<String,Object>>)` and CRUD layer `createMulti`/`create_multi` (`JDM-PARITY-RS-004`) |
| `_order`, `_sql_constraints`, `_parent_store`, `_log_access`, `_description` | Static model attributes compiled to additive `ModelDef` metadata (`JDM-PARITY-DECL-003..007`) |
| Field `related`, `inverse`, `search`, `default`, `copy` | `Field.related(path)`, `Field.inverseMethod(name)` (distinct from existing o2m `inverse(String)`), `Field.searchMethod(name)`, `Field.defaultMethod(name)`, `Field.copy(boolean)` |
| Domain expressions and x2many command tuples | Existing `List<Object>` domain representation, `Query`, and typed `Command` factories (`JDM-PARITY-FIELD-004`) |
| Python kwargs / optional arguments | Trailing `@Kwargs Map<String,Object>` parameter on Java model methods and `callKw(...)` on typed facades (`JDM-PARITY-METH-001`) |
| Python recordsets as method parameters | Java `Record<C>`/`ModelSet<C>` parameters bound to the caller's `Env` (`JDM-PARITY-METH-001`) |
| `fields_get` metadata | `ModelSet.fieldsGet()` plus existing `ModelIntrospector` / `ModelApiSchema` projections (`JDM-PARITY-RS-003`, `JDM-PARITY-SCHEMA-001`) |

Java naming rule: public static field identifier = ORM field name (existing rule, `JDM-FIELD-001`); Odoo snake_case names such as `partner_id` are legal Java identifiers and remain the canonical metadata names. New API names use Java camelCase with snake_case aliases where an Odoo method is overridable (`create_multi`/`createMulti`).

### 9.4 Implemented baseline before parity Phases 1–2 (verified)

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

### 9.5 Requirement register

Each row states one normative requirement. "Current gap" records verified absent or incomplete behavior in the pre-parity implementation; it is not a claim that the capability exists elsewhere. Requirements MUST preserve the permanent boundaries in §9.2 and obey `JDM-PARITY-COMPAT-001`/`-002`.

#### 9.5.1 Declaration and model metadata

| ID | Odoo ORM capability | Current gap | Normative requirement |
| :--- | :--- | :--- | :--- |
| `JDM-PARITY-DECL-001` | Model fields inherited through the Python class MRO | `compileFields` scans only `cls.getDeclaredFields()` | `ModelClassCompiler` MUST collect static `Field` descriptors declared on the model class and on every non-model Java superclass in the inheritance chain, in base-first declaration order; a field name declared more than once in the chain or shadowing an inherited field MUST fail activation before publication; methods inherited from non-model superclasses keep their existing layer behavior. |
| `JDM-PARITY-DECL-002` | `_inherit` can set model attributes | Extension declarations expose only `_inherit`, `_inherits`, `_rec_name` | A class declaring static `_inherit` MUST accept the same non-structural static model attributes as a new-model declaration that the runtime supports (`_rec_names_search`, `_transient`/limits, `_immutable`, `_description`, `_order`, `_log_access`, `_parent_store`, `_sql_constraints`) and compile them as additive `ModelDef` extension metadata; conflicting values for an existing singleton attribute (`_rec_name`, `_order`, `_description`, flags) MUST be rejected before publication; `_abstract` remains valid only on new-model declarations. |
| `JDM-PARITY-DECL-003` | `_order` default ordering | `ModelDef` has no default order; `Query.select` sorts by id when no order is given | Models MUST support a static `_order` attribute on model and extension classes and `ModelDef.Builder.order(String)`, validated at composition against existing stored, sortable fields/paths. Searches with no explicit `Query.order` MUST apply the model's default order (id ascending when unset, preserving current behavior); explicit `Query.order` overrides it. Memory and JDBC paths MUST produce identical ordering and deterministic id tie-breaks. |
| `JDM-PARITY-DECL-004` | `_log_access` and automatic `create_uid`/`write_uid`/`create_date`/`write_date` | Only transient `create_date` is populated; no `logAccess` flag or audit-field maintenance | Models MUST support a `logAccess` attribute/flag. When enabled, the model MUST expose `create_uid`, `write_uid`, `create_date`, and `write_date` fields, populate them on create/write with the acting uid and current time, keep them readonly to callers (writable only by system/sudo paths), include them in introspection/schema, and not break existing required/compute/constraint/rpc behavior. The change MUST NOT alter existing models by default: enabling follows an explicit declaration or a preference whose default preserves current behavior (`JDM-PARITY-COMPAT-001`). |
| `JDM-PARITY-DECL-005` | `_sql_constraints` declarative database constraints | No model-level declarative unique constraints; `ModelDef` has only field-constraint methods | Models MUST support named declarative unique constraints through `ModelDef.Builder.sqlConstraint(...)` and a static `SqlConstraint[] _sql_constraints` array usable on model and extension classes. The supported declarative constraint type is `unique(fields)` on stored scalar/comparable fields; unknown/unsupported constraint types, empty names/fields, duplicate names, and references to missing or non-stored/non-scalar fields MUST fail validation before publication. Enabled constraints MUST be enforced on create and write inside the existing transaction/undo boundary with the declared message, rolling back all effects on failure; JDBC enforcement MUST be safe against concurrent writers (no committed duplicate), and introspection/schema MUST expose constraints. Arbitrary SQL text is explicitly not part of this requirement. |
| `JDM-PARITY-DECL-006` | `_parent_store = True` with maintained `parent_path` | Runtime infers parent-store behavior only when a model declares `parent_path` plus self-referential `parent_id`; no model flag | Models MUST support an explicit static `_parent_store` flag on model and extension classes and `ModelDef`. When true, the model MUST validate a stored self-referential `parent_id` many2one and ensure `parent_path` is part of effective metadata and maintained on create, parent change, and unlink; `child_of`/`parent_of` MUST use the materialized path consistently; invalid declarations (missing self-referential `parent_id`, incompatible `parent_path`) MUST fail before publication. An unspecified flag MUST preserve the existing `parent_path`-presence inference so current models keep working. |
| `JDM-PARITY-DECL-007` | `_description` model metadata | `ModelDef` had no description | Models MUST accept an optional static `_description` string on model and extension classes and `ModelDef.Builder`; it is metadata-only and MUST appear in `ModelIntrospector` and `ModelApiSchema` without affecting runtime behavior. |

#### 9.5.2 Field descriptors, types, and field-level behavior

| ID | Odoo ORM capability | Current gap | Normative requirement |
| :--- | :--- | :--- | :--- |
| `JDM-PARITY-FIELD-001` | `related="path"` fields | No related descriptor or runtime dependency derivation | `Field.related(String path)` MUST compile to `FieldDef` metadata and evaluate the dotted relation path through existing ORM/`Values`/`Expr` semantics. Non-stored related fields MUST read on demand; stored related fields MUST be recomputed when path dependencies change (through existing trigger/dependency machinery), MUST derive dependencies from the path, MUST default to readonly unless explicitly written, and MUST reject malformed paths, missing first-hop fields/comodels, or conflicting `compute`/`related` declarations at compile/activation time. Related fields over `_inherits` proxy fields follow proxy read/write rules. |
| `JDM-PARITY-FIELD-002` | Field attributes `help`, `index`, `copy`, `domain`, `context` | `FieldDef` has none of these attributes | `Field`/`FieldDef` MUST support `help`, `index(boolean)`, `copy(boolean)`, `domain(String)`/`List<Object>` and `context(String)` descriptors with these semantics: `help` is metadata; `index` is a storage hint with no uniqueness semantics; `copy` controls `Record.copy` (`JDM-PARITY-RS-002`); relation `domain` and `context` are metadata consumed by clients and schema and do not add server-side write rejection beyond existing relation existence/ACL. All five MUST be exposed through `ModelIntrospector`/`fields_get` and `ModelApiSchema`, and malformed attribute values MUST fail validation before publication. |
| `JDM-PARITY-FIELD-003` | Typed temporal/reference/priority/properties values and factories | `Date`/`DateTime` are plain `String`; no `Priority`/`Properties` factories; no typed temporal/reference accessors | JDM MUST provide typed helpers without changing storage/wire formats: `Record` accessors converting `Date` ↔ `java.time.LocalDate` and `DateTime` ↔ `java.time.Instant` (null/empty stays null; malformed stored/input strings raise `IllegalArgumentException`), `fields.Priority()` mapping to a documented selection keyset, `fields.Properties()` mapping onto the existing JSON/flexible-property contract (no new field type without a runtime consumer), and typed `Reference` parse/format helpers. Existing `fields.Date()`/`DateTime()` descriptor Java types remain compatible. |
| `JDM-PARITY-FIELD-004` | x2many write commands (Odoo command tuples 0–6) | No `Command` type and no command execution in `Env`; x2many writes replace id lists only | JDM MUST provide immutable typed command factories (`create`, `update`, `delete`, `unlink`, `link`, `clear`, `set`; codes 0–6) accepted by `Record.set`/`write`, `ModelSet.write`, create values, and existing list/map RPC inputs. `Env` MUST execute all commands in order under the existing transaction/undo/ACL/inverse-sync/ondelete/compute-trigger semantics, reject unknown codes, wrong arity, missing target ids, and cross-Env/model records with explicit errors, and remain exact between Memory and JDBC stores. |
| `JDM-PARITY-FIELD-005` | `ondelete='set default'` | `OnDelete` has only `RESTRICT`, `SET_NULL`, `CASCADE` | `OnDelete` MUST add `SET_DEFAULT` with Odoo semantics: when a referenced record is unlinked, referencing many2one/related fields are written to the field's declared default value (or cleared when Odoo would clear); scalar fields reject `SET_DEFAULT`; cycle, ACL, undo/rollback, and trigger behavior remain identical to existing `ondelete` paths. |
| `JDM-PARITY-FIELD-006` | Field `inverse` write-back for computed fields | Implemented: `Field.inverseMethod(String)`/`FieldDef.inverseMethod`, compile/activation validation, transactional write-back with re-entry guard and rollback, metadata/codec projection | JDM MUST add a distinct `Field.inverseMethod(String)` (and `FieldDef` metadata) for computed-field write-back, preserving existing `inverse(String)` o2m semantics. The referenced public instance method MUST be validated at compile/activation time; writing the computed field MUST invoke it with the assigned value under the existing Env transaction/undo/ACL boundary, prevent recursive re-entry into the same field write, and roll back all writes on failure. |
| `JDM-PARITY-FIELD-007` | Custom field `search` methods and domains on non-stored fields | No `search` field method; `fields_get` marks non-stored fields non-searchable | JDM MUST support `Field.searchMethod(String)` referencing a public static model method `List<Object> method(Env, String operator, Object value)` (canonical domain return) and MUST make domains over non-stored computed/related fields evaluate exactly (no silent omission). Custom search methods MUST be validated at compile/activation, used by `search`/`searchCount`/`searchRead`/`readGroup`/`nameSearch` and relation domain checks, and MUST remain exact/pushdown-equivalent for Memory and JDBC paths; invalid method names/signatures/returns fail before publication. `fields_get` searchable/sortable/groupable flags MUST reflect the actual supported operations. |
| `JDM-PARITY-FIELD-008` | Callable field defaults (`default=lambda self: ...`) | `Field.defaultValue(T)` stores only a constant | JDM MUST support `Field.defaultMethod(String)` referencing a public static model method (leading `Env` parameter) returning a value compatible with the field. The method MUST be validated at compile/activation, run inside `Env` on create and `defaultGet` (respecting context `default_*` overrides and ACL field visibility), and its metadata name MUST be exposed by introspection/schema without serializing the method body (`§9.2`). |

#### 9.5.3 Recordset, CRUD, copy, batch and method dispatch

| ID | Odoo ORM capability | Current gap | Normative requirement |
| :--- | :--- | :--- | :--- |
| `JDM-PARITY-RS-001` | Recordset algebra: `exists`, `filtered`, `filtered_domain`, `mapped`, `sorted`, union/intersection/difference, `ensure_one` | Untyped `RecordSet` has these; typed `Record<T>`/`ModelSet<T>` do not | Typed facades MUST provide `ensureOne()`, `exists()`, `filtered(Predicate<T>)`, `filteredDomain(List<Object>)`, `mapped(Field<F>)` (relational fields flatten to related ids/records consistently with `RecordSet.mapped`), `sorted(String)` and `union`/`intersect`/`subtract` compatible with `RecordSet`. Operations MUST preserve Env identity, model identity, order, typed class, ACL, read-override dispatch rules and compute behavior; mismatched Env/model/class operands MUST raise explicit errors. |
| `JDM-PARITY-RS-002` | `copy(default=None)` | No `copy` on `Env`, `Record`, or `ModelSet` | `Record.copy(Map<String,Object> defaults)` (plus `ModelSet` convenience if useful) MUST create a duplicated recordset through the existing CRUD/layer chain, copying stored data fields per `Field.copy` semantics, excluding `id` and audit fields, honoring defaults as overrides, applying Odoo copy rules for o2m (child copies) and m2m/x2many per §9.3, checking ACL, running in one transaction with full rollback on failure, and working identically on Memory/JDBC. `copy` MUST be overridable as a model method layer (`JDM-PARITY-METH-002`). |
| `JDM-PARITY-RS-003` | `default_get(fields_list)`, `name_create(name)`, `fields_get(...)` | `Env.defaultGet`/`Env.nameCreate` and `ModelIntrospector.fieldsGet` exist, but no typed facade entry points | `ModelSet<T>` MUST expose typed `defaultGet(List<String>)`, `nameCreate(String)` and `fieldsGet()` delegating to the existing ORM metadata semantics (ACL field visibility, i18n, context defaults) and routing through overridable model method layers (`JDM-PARITY-METH-002`); return shapes MUST match existing RPC payloads while typed values remain the same Java representations used elsewhere. |
| `JDM-PARITY-RS-004` | Batch create (`@api.model_create_multi` / `create(vals_list)`) | `Env.create` and `ModelSet.create` accept one map; RPC `create` accepts one map; no batch override | JDM MUST provide atomic batch creation: `Env.createMulti(model, List<Map<String,Object>>)`, `ModelSet.create(List<Map<String,Object>>)` returning a recordset of all created ids, RPC `create` accepting either one map (existing) or a list of maps (Odoo 19 shape), and a `createMulti`/`create_multi` model override layer with base fallback. A batch MUST execute in one transaction/undo boundary (all created or none on failure), preserve creation order, honor single-record `create` overrides per item when no batch override is declared, support x2many commands, computes, constraints, unique constraints, automation and ACL exactly like single create, and reject non-map items cleanly. |
| `JDM-PARITY-RS-005` | Recordset singleton and multi-record consistency | `id()` enforces singleton, but `get` reads the first record silently and new collection operations are absent | New typed operations MUST NOT silently truncate multi-record sets: value-singleton accessors MUST throw `IllegalStateException` naming the record count, while multi-value access MUST use explicit `mapped`/row APIs. `ensureOne()` and `id()` MUST share the singleton rule; `get`/`getRaw`/`set` retain documented compatibility behavior (first-record read; write-all set) with explicit Javadoc, and tests MUST cover empty/single/multi sets for every new accessor. |
| `JDM-PARITY-RS-006` | `fetch(fields)` / `search_fetch(domain, fields, order)` caching conveniences | No typed fetch/searchFetch; only `Env.prefetch` and `searchRead` maps | JDM SHOULD provide `Record.fetch(String... fields)` (prefetch into the existing read cache/override-safe path without persisting) and `ModelSet.searchFetch(List<Object>/Query, String... fields)` returning a typed recordset. They MUST use existing `Env` prefetch/read paths, preserve ACL/compute/read-override rules, and not introduce a second cache; if omitted from an implementation phase, the gap MUST remain recorded. |
| `JDM-PARITY-METH-001` | Rich method arguments: recordsets, collections, nullable values, keyword/optional arguments | Whitelist is limited; RPC `kwargs` are dropped for declared Java methods; no typed record parameters or `@Kwargs` | Model methods MUST accept all JSON-compatible values (nullable `String`/wrappers/`List`/`Map`/`Object`, numbers with checked narrowing to Java parameter types, booleans, lists, maps), plus typed `Record<C>`/`ModelSet<C>` parameters bound to the caller's `Env` (accepting a single id, id list, or matching typed record/recordset; rejects wrong model/Env). Java methods MUST express optional/named arguments through a trailing `@Kwargs`-annotated `Map<String,Object>` parameter (validated at compile time, forwarded from RPC `kw`); non-empty `kw` sent to a method without `@Kwargs` MUST fail explicitly rather than be dropped. Typed facades MUST expose `callKw(method, args, kw)`; positional `call`/`Env.invoke` remain. Overloads remain rejected, and Java's lack of overloads/default arguments MUST be documented as the adaptation boundary. |
| `JDM-PARITY-METH-002` | Model layers for overridable lifecycle/helper methods (`copy`, `default_get`, `name_create`, `fields_get`, `onchange`, batch `create`) | Only the ten CRUD base methods have canonical override dispatch; typed facades for the other methods do not exist | The canonical method-layer chain MUST cover the ten existing CRUD methods plus `copy`, `default_get`, `name_create`, `fields_get`, `onchange`, and batch create (`createMulti`/`create_multi`), with typed facade entry points, `invokeSuper`/base fallback, camelCase aliases, compile-time signature validation, generation-pinned dispatch and ACL entry points. Existing CRUD argument/kw maps and `JDM-FIX-CRUD-001` behavior MUST remain unchanged. |

#### 9.5.4 Domains, queries, and grouping

| ID | Odoo ORM capability | Current gap | Normative requirement |
| :--- | :--- | :--- | :--- |
| `JDM-PARITY-QRY-001` | Full domain operator set including `=like`, `not =like`, and `any`/`not any` subdomains | `Domain` lacks `=like` and `any`/`not any`; `=ilike` shares internal kind with `=?`; no semantics matrix | `Domain` MUST implement and document the full operator matrix for equality/inequality, ordering, `in`/`not in`, `like`/`not like`, `ilike`/`not ilike`, `=?`, `=like`, `=ilike` with exact Odoo matching semantics, `child_of`/`parent_of`, geospatial operators, and nested `any`/`not any` subdomains over x2many/relational paths. Invalid operator/operand arity MUST raise explicit errors. Memory and JDBC paths MUST agree on every operator (including null handling and case folding), verified by a shared conformance matrix. |
| `JDM-PARITY-QRY-002` | `read_group` date/time granularity and range bounds | `ReadGroup` supports scalar group-by and `count/sum/avg/min/max` only; no granularity, `__range`, or timezone handling | `read_group` MUST support Odoo date/datetime granularity specifications (`field:day`, `field:week`, `field:month`, `field:quarter`, `field:year`), group labels, `__range` boundaries, and deterministic timezone handling from context (`tz`, default UTC), in addition to existing `__count`/`__domain`/aggregates. Results MUST be identical between Memory and JDBC paths, date boundaries MUST be tested across month/year/quarter/timezone edges, and invalid granularities/fields MUST fail explicitly. |
| `JDM-PARITY-QRY-003` | Arbitrary dotted relation paths and nested domains | `Domain` hard-caps dot paths at 3 hops; nested relation traversal coverage is limited | Dotted domain paths MUST be validated against composed metadata (fields, relations, proxies, related fields) and support the full traversable relationship depth permitted by metadata, not a hardcoded 3-hop limit. Evaluation and any SQL/JDBC pushdown MUST agree exactly, guard against cycles and excessive depth with explicit bounded errors, and preserve existing `MAX_DOT_HOPS`-compatible behavior for previously valid domains. |

#### 9.5.5 Onchange, schema, and compatibility

| ID | Odoo ORM capability | Current gap | Normative requirement |
| :--- | :--- | :--- | :--- |
| `JDM-PARITY-ONCHANGE-001` | `@api.onchange` methods and programmatic onchange API | Implemented: `jodoo.core.orm.OnchangeService` core with web shell delegation, typed `ModelSet.onchange`, `@Onchange` staged overlay with deterministic ordering and legacy `onchange` base composition | The onchange evaluation core MUST live in a layer accessible to `jodoo.core.orm` (e.g., `jodoo.core.orm.OnchangeService`) with the web service delegating to it and existing `/web/dataset/onchange` payloads unchanged. JDM MUST expose typed `ModelSet.onchange(Map<String,Object> values, String fieldName)` (result with staged values and optional warning/domain maps, ACL-filtered) and `@Onchange({"field", ...})` on public instance no-argument methods that read/write staged fields through typed `Record` accessors on a non-persisting overlay, without persisting, triggering automation, or bypassing ACL/undo; trigger fields and method declarations MUST be validated before publication, and multiple onchange layers MUST compose deterministically with existing method-layer order. |
| `JDM-PARITY-SCHEMA-001` | `fields_get` and schema reflect all ORM capabilities | `ModelApiSchema`/`ModelIntrospector` lack parity metadata and capability flags | `ModelIntrospector`/`fields_get` and `ModelApiSchema` MUST expose every new metadata item from this document (model attributes, field attributes, related/inverse/search/default method names, constraints, audit/order/parent-store flags, typed capabilities where relevant) without adding a second metadata store; existing document shapes (`kind`, `json_schema_dialect`, embedded `json_schema` with `$schema`, `annotation_sources`, unknown-model rejection) MUST remain compatible, and no `/admin/jdm` route or `jdm_schema` action may be added (`JDM-FIX-ADMIN-001`). |
| `JDM-PARITY-COMPAT-001` | Backward-compatible evolution | New semantics could alter existing model behavior | Every requirement MUST preserve existing public APIs and wire contracts (`JDM-COMPAT-001`) or document an explicit additive replacement (e.g., `inverseMethod` beside o2m `inverse`). Any behavior that changes defaults for existing models (notably audit fields/log access, copy behavior, order, searchability flags) MUST remain opt-in or be governed by a documented preference whose default preserves existing behavior; documentation and the change record MUST state the decision. Existing JDM feature scenarios and all core/addon tests MUST stay green. |
| `JDM-PARITY-COMPAT-002` | Architectural invariants | Multi-phase implementation could add parallel machinery | All parity behavior MUST flow through existing `ModelDef`/`FieldDef`/`Method`/`Registry`/`Env`/`Store`/`AccessControl` and `Call` dispatch; no code generation, proxies, annotation processing, third-party dependencies, method-body serialization, new package cycles, or side stores. All reads/writes MUST be ACL-checked through `Env`, all failures MUST roll back within the existing undo/transaction boundary and leave Registry generations/data unchanged, and hostile inputs MUST fail with explicit `IllegalArgumentException`/`IllegalStateException` rather than NPE/panic. |

### 9.6 Requirement-to-phase map

| Phase | Name | Requirements |
| :--- | :--- | :--- |
| Phase 1 | Declaration and descriptor parity | `JDM-PARITY-DECL-001`, `JDM-PARITY-DECL-002`, `JDM-PARITY-DECL-003`, `JDM-PARITY-DECL-006`, `JDM-PARITY-DECL-007`, `JDM-PARITY-FIELD-002`, `JDM-PARITY-FIELD-003`, `JDM-PARITY-FIELD-005`, `JDM-PARITY-FIELD-008` |
| Phase 2 | Typed recordset, CRUD, x2many and method adaptation | `JDM-PARITY-RS-001`, `JDM-PARITY-RS-002`, `JDM-PARITY-RS-003`, `JDM-PARITY-RS-004`, `JDM-PARITY-RS-005`, `JDM-PARITY-RS-006`, `JDM-PARITY-FIELD-001`, `JDM-PARITY-FIELD-004`, `JDM-PARITY-METH-001`, `JDM-PARITY-METH-002` |
| Phase 3 | Query, domain and grouping parity | `JDM-PARITY-QRY-001`, `JDM-PARITY-QRY-002`, `JDM-PARITY-QRY-003`, `JDM-PARITY-FIELD-007` |
| Phase 4 | Transactional behavior, onchange and schema closure | `JDM-PARITY-DECL-004`, `JDM-PARITY-DECL-005`, `JDM-PARITY-FIELD-006`, `JDM-PARITY-ONCHANGE-001`, `JDM-PARITY-SCHEMA-001`, `JDM-PARITY-COMPAT-001`, `JDM-PARITY-COMPAT-002` |

**Implementation status:** Phase 1 and Phase 2 are implemented and verified, and Phase 4 is partially implemented and verified for `JDM-PARITY-FIELD-006` (computed-field `inverseMethod`) and `JDM-PARITY-ONCHANGE-001` (ORM onchange core, typed `ModelSet.onchange`, `@Onchange`) (`JDM-PARITY-*` scenarios in `features/developer_model_api_parity.feature` map 1:1 to `DeveloperModelApiParityBddTest.java`; full `./run-tests.sh` PASS). Phase 3 and the remaining Phase 4 requirements (`JDM-PARITY-DECL-004/005`, `JDM-PARITY-SCHEMA-001`, `JDM-PARITY-COMPAT-001/002`) remain open and MUST NOT be treated as delivered.

Dependencies: Phase 1 items are independent of each other except `JDM-PARITY-FIELD-002` (`copy` flag) before `JDM-PARITY-RS-002`; Phase 2 `JDM-PARITY-RS-002` depends on `JDM-PARITY-FIELD-002`; Phase 2 `JDM-PARITY-METH-002` includes Phase 2's new entry points and the `onchange` layer delivered with Phase 4 `JDM-PARITY-ONCHANGE-001`; Phase 3 `JDM-PARITY-FIELD-007` depends on `JDM-PARITY-METH-002` for search-method layers; Phase 4 `JDM-PARITY-DECL-004`/`JDM-PARITY-DECL-005` must be covered by Phase 2 batch-create tests before closure. Phases MAY be delivered as multiple additive PRs; each requirement MUST NOT be marked complete until its scenarios and tests exist.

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
  6. Run full compatibility/invariant audit: existing JDM and ORM tests, generation pinning/uninstall/rollback, ACL/sudo, pure-JDK/package dependency check, no codegen/method-body serialization; update §2.13/§3.4 and §9.6/§9.7 status only after verification.
- **Exit criteria**: audit fields, unique constraints (including concurrent JDBC duplicate rejection), inverse write-back, and onchange all pass positive/negative/rollback/ACL tests with unchanged `generation` on failure; schema reflects every parity metadata item; all parity scenarios pass; full `./run-tests.sh` PASS; documentation status updated with evidence.
- **Implementation status**: Partially implemented and verified. Delivered: `JDM-PARITY-FIELD-006` (in `Field`/`FieldDef`/`Registry`/`Env.write` inverse dispatch with re-entry guard and rollback, metadata and `DeclarativeModelDefCodec` support, compile/activation validation) and `JDM-PARITY-ONCHANGE-001` (ORM `jodoo.core.orm.OnchangeService` core with web shell delegation, typed `ModelSet.onchange`, `@Onchange` annotation and staged overlay compilation/composition, deterministic order, legacy `onchange` base composition and ACL filtering). Still open: `JDM-PARITY-DECL-004` audit stamping, `JDM-PARITY-DECL-005` declarative unique constraint enforcement/JDBC concurrency, `JDM-PARITY-SCHEMA-001` schema closure and `JDM-PARITY-COMPAT-001/002` closure audit. Phase 1/2 metadata preparation exists for the open items: `SqlConstraint` compiles and validates declarative unique metadata (no enforcement yet), and static `_log_access` declares audit flags as metadata without changing default audit behavior.

### 9.8 Verification strategy and acceptance gates

1. **Scenario-first coverage**: `features/developer_model_api_parity.feature` MUST contain at least one scenario per `JDM-PARITY-*` ID, written before implementation; `test/jodoo/core/bdd/DeveloperModelApiParityBddTest.java` MUST map 1:1 and be registered in `test/jodoo/core/test/TestSuite.java`. Existing `features/developer_model_api.feature`/`DeveloperModelApiBddTest.java` MUST remain green unchanged.
2. **Mandatory test dimensions per requirement** where applicable: normal path, boundary/empty/multi-record/null cases, hostile/malformed input, failure/rollback (including generation unchanged and no partial writes), ACL/sudo behavior, generation pinning/uninstall, compute/constraint interaction, Memory vs JDBC equivalence, and RPC/webclient shape compatibility. Unit-level tests supplement domain areas through existing test files (e.g., `test/jodoo/core/test/ExprDomainTest.java`, `StoreCrudTest.java`, `ComputeConstraintTest.java`, `InheritanceTest.java`, `MetadataTest.java`).
3. **Fixtures**: new fixture addons under `test/fixtures/addons/model_api_parity/` (explicit `manifest.toml model_classes` or `AddonCode.modelClasses()`) MUST cover valid declarations and deliberately invalid classes for activation rollback. Test fixtures are the only place for business models (invariant: core stays business-model free).
4. **No false completion**: a phase is complete only when its scenarios and TDD tests pass, `./run-tests.sh` passes without regression, and any changed default is documented or preference-gated (`JDM-PARITY-COMPAT-001`). Until then §9.6/§9.7 stay "specification only" for unimplemented items, and §2.13/§3.4 must not claim parity capabilities before verification.
5. **Documentation sync**: implementation updates must update §2.13/§3.4 (implemented surface and boundaries), the requirement/phase status in §9.6/§9.7, and `docs/README.md` if new mechanisms warrant explanation; they must not add commit hashes or state counters unrelated to behavior.

### 9.9 Resolved decisions and open questions

#### Resolved (binding for implementation)

1. **Projection only**: every requirement extends existing metadata/runtime; no second Registry/ORM/query engine, no runtime codegen/dynamic proxies, no Python (§9.1, §9.2).
2. **Naming disambiguation**: existing o2m `Field.inverse(String)` keeps its meaning; computed-field write-back is `Field.inverseMethod(String)`. Model-level unique constraints are `SqlConstraint`/static `_sql_constraints` and `ModelDef.Builder.sqlConstraint` with `unique(fields)` only; arbitrary SQL is out of scope.
3. **Compatibility defaulting**: audit fields/log access, default order behavior, copy semantics and searchability changes remain opt-in or preference-gated so existing models and wire payloads keep current behavior unless explicitly enabled (`JDM-PARITY-COMPAT-001`).
4. **Method adaptation**: overloads remain rejected; optional/named arguments use a trailing `@Kwargs Map<String,Object>` parameter plus `callKw`; typed `Record`/`ModelSet` parameters bind to the caller's Env; RPC `kwargs` MUST NOT be silently dropped.
5. **Onchange layering**: evaluation core lives in `jodoo.core.orm.OnchangeService` (no `orm` → `web` dependency) with `jodoo.core.web.OnchangeService` delegating to it; `@Onchange` methods operate on a non-persisting writable-overlay typed record, legacy three-parameter `onchange` layers compose through `invokeSuper` over the staged base, and results return staged values plus optional warning/domain maps with ACL filtering and no automation/persistence side effects.
6. **Constraint scope**: `_sql_constraints` parity is limited to declarative unique constraints; arbitrary SQL execution is rejected by design (hostile-input and pure-JDK boundaries).

#### Resolved during Phase 1–2 implementation

7. **`JDM-PARITY-FIELD-001` stored related fields**: stored related uses the existing expression-compute metadata path, not a second evaluator. `FieldDef.related` contributes to `depends`, `isComputed()` includes `related`, and `Env.evaluateCompute` evaluates `Values.path`; existing trigger/rank/flush settlement recomputes stored values, proxy-edge propagation notifies child computes when delegate fields change, and `Env.queueTriggers` expands link-field changes to proxy fields backed by that link. Non-stored related evaluates on demand; related defaults to readonly unless explicitly `.readonly(false)`; malformed paths, compute/related conflicts, missing first-hop fields/comodels and cyclic related fields fail at compile/activation before publication.
8. **`JDM-PARITY-RS-006` fetch APIs**: `Record.fetch(String...)` and `ModelSet.searchFetch(domain|Query, String... fields)` are implemented in Phase 2. They route through the existing `read`/search paths (including read overrides), preserve pinned Env/ACL/compute semantics, and add no second cache; empty recordsets do not trigger a read.
9. **`JDM-PARITY-METH-001` typed recordset parameters over RPC**: a typed `Record<C>` parameter accepts a single JSON integer id, a JSON list of integer ids, or an in-process `Record` bound to the same Env/model/class. A typed `ModelSet<C>` parameter accepts `null`, a same-Env `ModelSet` of the same model/class, or a same-Env typed `Record`; bare integer/list arguments for `ModelSet` are rejected with an explicit `IllegalArgumentException`. Wrong Env/model/class arguments fail explicitly. Optional/named arguments use a trailing `@Kwargs Map<String,Object>` parameter and `callKw`; RPC `kwargs` are forwarded, never silently dropped, and rejected when the called method declares no `@Kwargs`.
10. **`fields_get` and canonical layer entries**: `Env.fieldsGet` adds only field visibility filtering (no extra model ACL check), while CRUD `fields_get` overrides enter through `CrudMethods` and delegate via `invokeSuper`; `ModelIntrospector`/`ModelApiSchema` project the new Phase 1–2 metadata (`description`, `order`, `parent_store`, `log_access`, `sql_constraints`, `kwargs_methods`, field `help`/`index`/`copy`/`domain`/`context`/`related`/`default_method`). `CrudMethods.CANONICAL` includes `copy`, `default_get`, `name_create`, `fields_get`, `create_multi` and `onchange`; Java aliases include `copyRecord`, `defaultGet`, `nameCreate`, `fieldsGet`, `createMulti`, `searchCount`, `searchRead`, `readGroup`, `nameGet`, `nameSearch`. RPC `create` accepts either one map or a list of maps, with the list shape entering the `create_multi` layer.
11. **Declarative SQL constraints in Phases 1–2**: `SqlConstraint`/static `_sql_constraints` and `ModelDef.Builder.sqlConstraint` compile and validate name/uniqueness/stored-scalar metadata and are exposed in metadata/schema only; enforcement, rollback and JDBC uniqueness concurrency remain Phase 4 work and must not be assumed available.
12. **Validation and runtime hardening from implementation**: `Registry.compose` validates declarations (including related paths) before building triggers/rank so missing first-hop/comodel errors surface explicitly; `MetaModelDefs` ondelete selection includes `set_default` so meta-model sync accepts `SET_DEFAULT`; empty many2many reads return an empty list instead of recursively scanning the inverse; singleton value accessors (`getDate`/`getInstant`/`getReference`) throw `IllegalStateException` naming the count for both empty and multi-record sets while legacy `get`/`getRaw`/`set` keep their documented compatibility behavior.
13. **Implemented Phase 4 slice (`FIELD-006`, `ONCHANGE-001`)**: `inverseMethod` metadata is additive (`inverse_method`), `Field.inverse(String)` keeps o2m semantics, inverse methods require public instance single-parameter (`Object` or field-compatible) `void` methods validated at compile/activation, and `Env.write` invokes them inside the existing transaction/undo boundary with per-record recursive write rejection and full rollback on failure. Onchange evaluation keeps legacy web payloads by moving the core into `jodoo.core.orm.OnchangeService` (web shell delegates), exposes `ModelSet.onchange(values, fieldName)`, validates `@Onchange` declarations/triggers before publication, runs triggered methods in deterministic method-map order on a target-row-only writable overlay, refreshes dependent expression/`computeMethod` computes, and composes legacy `onchange` layers with the staged base through `CrudMethods.invokeBase`.

#### Open questions (resolve before the owning phase is implemented)

1. **`JDM-PARITY-DECL-004` audit field visibility**: whether `logAccess` is opt-in per model, via a global preference, or both; default MUST preserve existing behavior. Owning phase: Phase 4.
2. **`JDM-PARITY-DECL-005` JDBC concurrency mechanism**: whether uniqueness is enforced by a JDBC unique index/constraint generated from metadata or by a store-level transactional uniqueness index; must hold across processes and remain rollback-safe. Owning phase: Phase 4.
