# Jodoo Developer Model API — Architecture & Specification

This document is the authoritative specification. Implementation status, verified coverage, gaps and verification evidence are tracked separately in [DEVELOPER-MODEL-API-CONFORMANCE.md](./DEVELOPER-MODEL-API-CONFORMANCE.md).

**Scope:** A typed, Odoo-like Java developer API for declaring models, fields and business methods, projecting onto the existing meta model and ORM runtime without introducing a second Registry, a second metadata model, or a second method dispatch path.

**Normative terms:** `MUST`, `MUST NOT`, `SHOULD`, and `MAY` carry their RFC 2119/8174 meaning. Requirement identifiers use the `JDM-*` prefix and are stable for later Gherkin/BDD mapping (§7). Odoo ORM parity requirement identifiers use the separate `JDM-PARITY-*` prefix (§9.4).

**Related documents:** [ARCHITECTURE.md](./ARCHITECTURE.md), [ADDON-EXTENSION.md](./ADDON-EXTENSION.md), [PROJECT-ADDON.md](./PROJECT-ADDON.md), [MODULE-LIFECYCLE.md](./MODULE-LIFECYCLE.md), [META-MODEL.md](./META-MODEL.md), [ORM-SEMANTICS.md](./ORM-SEMANTICS.md), [DEVELOPER-MODEL-API-CONFORMANCE.md](./DEVELOPER-MODEL-API-CONFORMANCE.md).

---

## Preamble

### P1. Core design principle

> **Developer API is a projection of the existing Meta Model, not a replacement of the Meta Model.**

A Java model class is a developer-friendly declaration form. At activation time it is compiled into ordinary `ModelDef` / `FieldDef` / `FieldDef`-backed metadata and `jodoo.core.meta.Method` layers. `ModelDef` remains the single intermediate representation (IR) entering `Registry`; `Model` (meta), `Env`, `Call` and the store remain the only runtime.

### P2. Non-goals

The following are explicitly outside this API:

- Runtime bytecode generation, dynamic proxies, annotation processing at build time, `JavaCompiler` loading, or runtime source compilation.
- Classpath scanning, `ServiceLoader` discovery, or third-party dependencies.
- Replacing `ModelDef`, `FieldDef`, `Method`, `Call`, `MethodKind`, `Registry`, `RegistryManager`, `Env`, `MetaModelMutations`, or `DeclarativeModelDefCodec`.
- Changing JSON-RPC payloads, webclient protocol shapes, view contracts, or browser assets.
- Server actions, controllers, or AI contributions through model-class static attributes; those stay on `AddonCode`. Model-class `@Constraint` methods are supported (§2.6).

### P3. Naming decision

A developer base class named `jodoo.core.model.Model` cannot coexist with a `@Model` annotation in the same package: two types with the same simple name cannot share a package, and importing both in the same compilation unit is a compile-time error. The developer base class also collides conceptually with the existing composed model `jodoo.core.meta.Model`.

Resolution:

- Model classes declare Odoo-style static attributes (`_name`, `_inherit`, `_inherits`, `_rec_name`, `_abstract`, `_transient`, ...) instead of class annotations; there is no `@Model`/`@Inherit` annotation.
- Name the developer base class `jodoo.core.orm.Record<T extends Record<T>>`.

This preserves Odoo's model declaration style, makes the recordset semantics explicit, and avoids a second `Model` type. Because of the acyclic package rule (`model` depends only on `meta`; `orm` depends on `expr`/`meta`/`store`; `module` depends on `orm`), the base class `Record<T>` and `ModelSet<T>` live in `jodoo.core.orm` next to `Env`, the field descriptors, `ModelAttributes` and `SqlConstraint` live in `jodoo.core.model`, and the internal compiler lives in `jodoo.core.module`.

---

## 1. Architecture Overview

### 1.1 Projection pipeline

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

`AddonCode.MethodSpec` remains an addon-side contribution record, not an alternative to `ModelDef`: `ModuleManager.defsFor` already converts `MethodSpec` entries into `ModelDef.extendFor(module, model).method(...)` layers. `ModelClassCompiler` feeds the same three records, so the IR and the Registry are untouched.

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
| `_inherit` | `String` or `String[]` | Odoo inheritance: extension target(s), prototype parents or mixins (Odoo 20 accepts `str | list[str] | tuple[str, ...]`; Java arrays cover the list form) |
| `_inherits` | `Map<String, String>` | `_inherits` delegation entries `delegate model -> local link field` (§2.7) |
| `_abstract` | `boolean` | Abstract model / mixin; valid only on new-model declarations, rejected on extensions |
| `_rec_name` | `String` | Optional `_rec_name` (Odoo default: empty, falling back to `name`/`id`) |
| `_rec_names_search` | `String[]` | Extra `name_search` fields (`JDM-MODEL-ATTR-001`; Odoo default: empty) |
| `_transient` | `boolean` | Odoo `TransientModel`; cannot be changed by an extension class |
| `_transient_max_hours` | `double` | Transient vacuum age limit in hours, non-negative (`0` = none); Odoo 20 stores a float from `transient_age_limit` |
| `_transient_max_count` | `int` | Transient vacuum count limit, non-negative (`0` = none) |
| `_immutable` | `boolean` | Append-only: write/unlink rejected (jodoo extension, not an Odoo 20 model attribute) |
| `_description` | `String` | Optional `_description` metadata (Odoo default: `_name`) |
| `_order` | `String` | Optional `_order` default ordering (Odoo default: `id`) |
| `_parent_store` | `boolean` | Odoo `_parent_store` `parent_path` maintenance |
| `_parent_name` | `String` | Optional parent field name for `_parent_store`/`child_of`/`parent_of` (Odoo default: `parent_id`) |
| `_log_access` | `boolean` | Odoo `_log_access` flag (`JDM-PARITY-DECL-004`): when `true` on a concrete model, Registry composes the readonly stored audit fields `create_uid`/`write_uid`/`create_date`/`write_date` and `Env` stamps them on create/write; opt-in, default `false` preserves current behavior; Odoo 20 defaults it to `_auto` (`true` on `Model`, `false` on `AbstractModel`) and requires it `true` on `TransientModel` |
| `_sql_constraints` | `SqlConstraint[]` | JDM declarative unique constraints (`JDM-PARITY-DECL-005`): named `unique(fields)` constraints over stored scalar fields, validated before publication, enforced by `Env` on create/write with rollback and concurrency-safe store locking, and exposed in metadata; Odoo 19/20 no longer reads `_sql_constraints` and uses `models.Constraint`/`models.UniqueIndex` class attributes instead (§9.2) |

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
    public static final Field<Integer> partner_id =
            fields.Many2one(AttrPartner.class).required().ondelete(OnDelete.CASCADE).delegate();
}
```

Rules (`JDM-API-001`, `JDM-API-002`, `JDM-API-003`):

1. A compiled model class MUST be a public top-level or public static nested class, MUST extend `jodoo.core.orm.Record` (directly or through another model class), and MUST expose a public no-argument constructor. The constructor is used only to create short-lived bound recordset views; it MUST NOT perform ORM operations.
2. A class MUST declare at least one of static `_name` or static `_inherit`; a class declaring neither fails activation (`model class must declare static _name or _inherit`). Attributes MUST be declared on the class itself and MUST be `static`; a non-static attribute fails compilation (`model attribute <name> must be static`).
3. `_name` MUST be a non-null `String` matching `AddonCode.MODEL` (`invalid model name: ...`); `_inherit` MUST be a non-null `String` or `String[]` holding at least one valid model identifier without duplicates (`invalid inherit model`, `duplicate inherit model`).
4. A class declaring only `_inherit` is an in-place extension of its first entry and treats the remaining entries as mixins. A class declaring both `_name` and `_inherit` is an extension when `_inherit` contains `_name` (the target is `_name`, remaining entries are mixins) and otherwise a new model whose `_inherit` entries are prototype parents/mixins. An extension class MUST NOT change the target's abstractness or transientness (`_abstract = true` or a conflicting `_transient` value fails activation, matching Odoo 20 `_check_model_extension`), and `_table` is not a JDM declaration attribute.
5. New-model classes map to an `AddonCode.ModelSpec` contribution with `name = _name`, `recName`, `abstractModel`, `inherit` and compiled `FieldDef` fields.
6. Extension classes map to an `AddonCode.ExtensionSpec` targeting the extension target with additive fields and constraints, plus `MethodSpec` layers for the target model. The extension class does not own the model and is never itself a recordset type for `env.of`.
7. `_inherits` MUST be a non-null `Map<String, String>` from delegate model name to local link field; entries pass through the same validation and compilation as delegation entries (`_inherits` on an abstract model is rejected) (§2.7).
8. Missing, non-static, null, wrong-typed, malformed, empty or duplicate declarations and invalid flag values fail activation with `IllegalArgumentException` before a Registry generation is published.
9. Model class instances are not entity POJOs and hold no persisted state. All business state is read and written through `Env`; instance fields on model classes are not supported across calls and SHOULD NOT be declared.

`_name`/`_inherit`/`_inherits` declare model structure, while `_rec_name`, `_description`, `_order`, `_parent_store`, `_parent_name`, `_log_access`, `_rec_names_search`, `_transient`/limits, `_immutable` and `_sql_constraints` declare model flags and metadata, compiled into the existing `ModelDef` fields and runtime behaviors (§2.11, §2.13). Extension classes support additive contributions of the non-structural attributes except `_abstract`, `_transient` (transientness cannot be changed), `_table` and `_parent_name`; conflicting singleton attributes (`_rec_name`, `_order`, `_description`) are rejected at composition.

Odoo 20 attributes that are storage/runtime details and are outside this JDM declaration surface are `_table`, `_auto`, `_register`, `_sequence`, `_active_name`, `_fold_name`, `_check_company_auto`, `_allow_sudo_commands`, `_depends`, `_translate`, `_explanation` and the `CachedModel` `_clear_cache_*` attributes (§9.2).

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
- The Java static field identifier is the ORM field name. `partner_id`, `line_ids` and `name` are declared and used with their exact ORM spelling; the name pattern is enforced by `FieldDef.Builder`. There is no `.name(...)` modifier and no field-name annotation.
- The compiler scans static `Field` declarations across the class and its non-model Java superclasses base-first (`ModelClassCompiler.compileFields`): each static `Field` is compiled with its own identifier as name; non-static fields and non-`Field` fields are ignored; the same field name declared on both a superclass and subclass fails compilation (`duplicate model field ...`); an inherited static field is not re-registered on an extension subclass.
- Field order is base-first declaration order of non-model superclasses followed by the declaring class; it is presentation-only in jodoo (views and `ir.ui.view` define visible order). Models MUST NOT rely on cross-JVM field declaration order.
- Every modifier maps 1:1 to an existing `FieldDef.Builder` method: `label`, `required()`, `readonly()`, `defaultValue(T)`, `selectionLabel(String key, String label)`, `compute(String expression, String... dependsOn)`, `computeMethod(String method, String... dependsOn)`, `store(boolean)`, `inverse(String)`, `related(String path)`, `defaultMethod(String method)`, `searchMethod(String method)`, `help(String)`, `index(boolean)`/`index(String kind)` (`btree`, `btree_not_null`, `trigram`), `copy(boolean)`, `domain(String)`/`domain(List<?>)`, `context(String)`, `digits(int decimalPlaces)`, `precision(String name)`, `currencyField(String field)`, `groups(String...)`, `companyDependent()`, `translate()`, `delegate()`, `mask(String policy, String... revealGroups)`, `protect(String mode, String keyId)`, `track()`, `ondelete(OnDelete)` (including `SET_DEFAULT`), `srid(int)`, `geometryType(String)`.
- `related(path)` declares a related field: `FieldDef.related` implies `depends = List.of(path)`, defaults to readonly unless `.readonly(false)`, rejects blank/malformed paths and compute/related conflicts at descriptor build time, and is validated against composed metadata at activation; stored related values recompute through the existing trigger/rank/flush machinery and non-stored related values evaluate on read through `Values.path` (§2.13).
- `defaultMethod(name)` registers a callable default method: the referenced public static method must take `Env` as its only parameter and return a field-compatible value; `defaultValue` and `defaultMethod` are mutually exclusive. Defaults resolve in order `default_*` context override, `defaultValue`, `defaultMethod`.
- `searchMethod(name)` registers a custom field search method: the referenced public static method MUST take `(Env, String operator, Object value)` and return a `List<Object>` canonical domain; the name pattern is `[a-z_][a-z0-9_]*` and invalid names fail descriptor build, while invalid signatures or return types fail compilation and a missing method fails activation. Domain leaves on the field invoke the method with the operator and value and evaluate the returned domain instead of a stored-column comparison; this applies to `search`, `searchCount`, `searchRead`, `readGroup`, `nameSearch` and relation subdomain checks. Dotted leaves whose final field declares `searchMethod` fail explicitly. Non-stored computed and related fields evaluate exactly in domains, ordering and grouping on both Memory and JDBC paths, and `fields_get`/introspection `searchable`/`sortable`/`groupable` flags report the supported operations (§2.13).
- `help`, `index`, `copy`, `domain` and `context` are additive field attributes: blank `help`/`domain`/`context` fail validation; `domain`/`context` lists are stored as JSON strings; all five project through `ModelIntrospector`, `ModelApiSchema` and `fields_get` (§2.13). Odoo 20 `index` also accepts the string kinds `btree`, `btree_not_null` and `trigram`; the JDM boolean form only records index presence unless a kind string is supplied.
- `compute(...)` stores the existing `Expr` expression string and its `depends` list.
- `computeMethod(method, dependsOn...)` stores a Java compute method name (`FieldDef.computeMethod`, `FieldDef.Builder.computeMethod`) evaluated through method layers (§2.8).
- Relation descriptors created with `fields.Many2one(Class)` / `One2many(Class, inverse)` / `Many2many(Class)` retain the comodel class (`Field.comodelClass()`) and support typed relation accessors (§2.10).
- `delegate()` marks a `Many2one` as an `_inherits` delegation link (Odoo `delegate=True`); `_inherits` links MUST be `Many2one` with `delegate()`, `required()` and `ondelete(CASCADE|RESTRICT)` (§2.7).
- `digits(int)` is the decimal-places form supported by the builder, not the Odoo two-element `(total, places)` tuple; named precision uses `precision("...")`. Odoo 20 `Float` accepts `(total, decimal)`, a precision name, or falsy digits (unbounded NUMERIC) plus `min_display_digits`; total digits and `min_display_digits` are not represented by this descriptor surface (§9.2).
- `fields.Selection(String... keys)` supports static key/label lists only; Odoo 20 dynamic selection (callable or method name), `selection_add`, selection `ondelete` policy maps, `order_by_key`, `validate` and `group_expand` are outside the descriptor surface (§9.2).

Descriptor factories and Java type mapping:

| Factory | `T` | `FieldType` | Value observed by `get` | Notes |
| :--- | :--- | :--- | :--- | :--- |
| `fields.Char()` | `String` | `CHAR` | `String` | Odoo 20 `Char` also has `size`/`trim`/`translate`; JDM exposes `translate()` only (`size`/`trim` are outside the descriptor surface, §9.2) |
| `fields.Text()` | `String` | `TEXT` | `String` | |
| `fields.Html()` | `String` | `HTML` | `String` | Odoo 20 `Html` sanitizes by default (`sanitize=True`); JDM `String` carries no sanitize flags (§9.2) |
| `fields.Integer()` | `Integer` | `INTEGER` | `Integer` | |
| `fields.Float()` | `Double` | `FLOAT` | `Double` | `.digits(int)` applies; see the `digits` adaptation note above |
| `fields.Monetary()` | `Double` | `MONETARY` | `Double` | `.currencyField("currency_id")` |
| `fields.Boolean()` | `Boolean` | `BOOLEAN` | `Boolean` | |
| `fields.Date()` | `String` | `DATE` | `String` | Stored ISO string; typed `getDate`/`setDate` wrap `java.time.LocalDate`; Odoo 20 record values are Python `date` objects, so this is a Java representation adaptation |
| `fields.DateTime()` | `String` | `DATETIME` | `String` | Stored string; typed `getInstant`/`setInstant` wrap `java.time.Instant`; Odoo 20 record values are naive UTC Python `datetime` objects and expose `today`/`context_today`/`context_timestamp`/`to_datetime`/`to_string`/`start_of`/`end_of`/`add`/`subtract` helpers |
| `fields.Selection(String... keys)` | `String` | `SELECTION` | `String` | Static keys/labels only; Odoo 20 dynamic selection, `selection_add`, selection `ondelete`, `order_by_key`, `validate`, `group_expand` are outside this descriptor surface (§9.2) |
| `fields.Many2one(Class<? extends Record<?>> comodel)` | `Integer` | `MANY2ONE` | `Integer` or `null` | Comodel name from target class static `_name`; Odoo 20 returns an empty recordset when unset |
| `fields.One2many(Class<? extends Record<?>> comodel, String inverse)` | `List<Integer>` | `ONE2MANY` | `List<Integer>` | Sets `comodel` and `inverse`; Odoo 20 returns a recordset |
| `fields.Many2many(Class<? extends Record<?>> comodel)` | `List<Integer>` | `MANY2MANY` | `List<Integer>` | Odoo 20 returns a recordset |
| `fields.Binary()` | `String` | `BINARY` | `String` | JDM runtime representation; Odoo 20 uses `BinaryValue`/`BinaryBytes` and reads `{filename?, content: base64, size}` (§9.2) |
| `fields.Image()` | `String` | `IMAGE` | `String` | JDM runtime representation; Odoo 20 `Image` extends `Binary`, supports `max_width`/`max_height`/`verify_resolution`, and requires `_log_access = true` |
| `fields.Json()` | `Object` | `JSON` | `Object` | Maps/lists/scalars; Odoo 20 `Json` is non-searchable/non-indexable and deep-copies on read |
| `fields.Geometry()` | `String` | `GEOMETRY` | `String` | jodoo extension (no Odoo 20 `Geometry` field class); WKT string as produced by `GeoGeometry` |
| `fields.Reference()` | `String` | `REFERENCE` | `String` | `"model,id"` notation; typed `getReference`/`setReference` wrap `ReferenceValue`; Odoo 20 `Reference` requires a model `selection` whitelist and returns a recordset |
| `fields.Priority()` | `String` | `SELECTION` | `String` | jodoo convenience factory (not an Odoo 20 field class; Odoo models declare priority as `fields.Selection`) mapping to a documented selection keyset |
| `fields.Properties()` | `Object` | `JSON` | `Object` | JDM JSON-backed adaptation; Odoo 20 `Properties` is a distinct `type='properties'` field with `definition="container.definition_field"`, a companion `PropertiesDefinition` field, `list[dict]` read values, `copy=False` and `precompute=True` (§9.2) |

The value column matches existing `Values.coerce` behavior: `INTEGER` is `Integer`, `FLOAT`/`MONETARY` are `Double`, `BOOLEAN` is `Boolean`, and `CHAR`/`TEXT`/`HTML`/`DATE`/`DATETIME`/`SELECTION`/`BINARY`/`IMAGE` are strings. These Java values are JDM representations; Odoo 20 ORM values are recordsets for relational/`Reference` fields, `date`/`datetime` objects for temporal fields, and `BinaryValue` for binary fields. Odoo 20 field classes not represented by JDM factories are `Many2oneReference` (`model_field`), `PropertiesDefinition` and `Id` (the automatic `id` field); `Priority` and `Geometry` are jodoo extensions. Automatic fields `id`, `display_name` and the `_log_access` audit fields (`create_uid`, `create_date`, `write_uid`, `write_date`) follow `JDM-PARITY-DISPLAY-001` and `JDM-PARITY-DECL-004`.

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
3. Public instance methods whose names are in `CrudMethods.CANONICAL` (`create`, `write`, `unlink`, `read`, `search`, `search_count`, `search_read`, `read_group`, `_read_group`, `name_get`, `name_search`, plus parity helpers `copy`, `default_get`, `name_create`, `fields_get`, `create_multi`, `onchange`) are supported as canonical override layers (`JDM-CRUD-001`, §2.9, §2.13): they compile with `MethodKind.UNDECLARED` and canonical arguments, are entered through `CrudMethods.invoke`, and delegate downward with `invokeSuper(args)` / `superWith(vals)`; snake_case names and camelCase aliases (`copyRecord`, `defaultGet`, `nameCreate`, `fieldsGet`, `createMulti`, `searchCount`, `searchRead`, `readGroup`, `nameGet`, `nameSearch`) map to the same layers. Static CRUD declarations are rejected with `IllegalArgumentException`. `name_get` is an Odoo ≤16 legacy API (deprecated in 17 and absent from Odoo 18–20, which use the automatic `display_name` field, `_compute_display_name` and `_search_display_name`); `create_multi`/`createMulti` is a JDM layer alias because Odoo 20 decorates `create` itself with `@api.model_create_multi`; `onchange` supports the canonical Odoo 20 four-argument layer and adapts legacy three-argument layers (§2.9). The `display_name` parity target is `JDM-PARITY-DISPLAY-001`.
4. Instance methods receive the positional `args` of the method layer converted to their declared parameter types. Supported parameter types: `String`, `boolean`/`Boolean`, `int`/`Integer`, `long`/`Long`, `double`/`Double`, `List<?>`, `Map<String, Object>`, `Object`, typed `Record<C>` and typed `ModelSet<C>` parameters (§2.13). A trailing `@Kwargs Map<String, Object>` parameter receives RPC/call kwargs; positional arity is fixed (optional/kwargs methods accept the positional prefix and an empty map when kwargs are absent). Numeric conversion is exact (fractional values are not truncated and out-of-range `long` values are rejected); `Object` parameters accept only JSON-compatible values (null, String, Boolean, finite Number, List, string-keyed Map); `null` for primitive parameters and wrong/foreign/incompatible arguments fail with `IllegalArgumentException`.
5. A `MODEL` static method's first parameter is always `Env` and is supplied by the adapter; remaining parameters follow rule 4. `MethodKind.MODEL` dispatch already normalizes the recordset to empty and forbids `self` field reads on `Call`.
6. Return values are passed through unchanged. A `void` method returns `null`. `InvocationTargetException` is unwrapped and the original exception is propagated to the caller.
7. Business methods that must respect all addons' extensions are invoked through layer dispatch (`record.call("action_confirm", args)`, `env.invoke(...)`, JSON-RPC, controllers). A direct Java call is defined in §4.2.
8. Odoo 20 method decorators map to JDM annotations in `jodoo.core.model` validated before publication: `@depends_context({"key", ...})` on a public instance no-argument non-stored compute method (context-key changes recompute the non-stored value; metadata exposes field `depends_context` and model `depends_context_methods`); `@ondelete(at_uninstall = true|false)` on a public instance no-argument `_unlink_if_*`/`_unlink_except_*` guard run before unlink (throwing aborts and rolls back; the `at_uninstall` argument is mandatory and `false` skips the guard during module uninstall); `@Private` on a public method rejects RPC calls while Java/typed calls stay available; `@Readonly` on a public non-write method runs RPC calls in a read-only `Env` view where creates, writes, unlinks, copies and non-read SQL fail explicitly. Odoo private `_`-prefixed methods still participate in MRO overriding; in JDM only public methods become layers, so overridable methods MUST be public (§4.1, §6.2, §9.4.3).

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
    public static final Field<Integer> partner_id =
            fields.Many2one(DemoPartner.class).required().ondelete(OnDelete.CASCADE).delegate();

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
   cycle exists. Matching Odoo 20 `_check_inherits`, the link field MUST also be
   declared with `delegate()`, `required()` and `ondelete(CASCADE)` or
   `ondelete(RESTRICT)`; missing or incompatible link declarations fail activation
   before publication.
3. Proxy fields are read and written through the link by `Env`; Odoo 20
   implements delegated fields as non-stored related fields
   (`related = link + "." + field`, `related_sudo = false`) and exposes them on
   the composed model's field map. Creating a child with delegated values and no
   link auto-creates the delegate record. Typed reads may use the delegate
   model's `Field` descriptor on the child recordset (for example
   `get(DemoPartner.name)`). Chained `_inherits` delegation is not guaranteed by
   Odoo 20 and is outside this contract (§9.2).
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
   by `.`; non-empty, no duplicates; no path segment may be `id`, matching Odoo
   20 `@api.depends`, which raises `NotImplementedError("Compute method cannot
   depend on field 'id'.")`) before publication, records them on the
   `ModelDef` and merges them (deduplicated, order preserved) into every field
   whose `computeMethod` names that method in addition to any explicit
   `dependsOn`. A model or extension `@depends` method that matches no
   composed compute field fails activation (`depends method is not a compute
   method`). Extension overrides may add `@depends` paths; they merge into the
   composed field's `depends` during composition, and all existing trigger,
   rank, dotted/`_inherits` propagation, unknown-field, self-dependency and
   cycle detection behavior applies unchanged. Context-dependent non-stored
   computes use `@depends_context({"key", ...})` on the compute method: keys
   are non-empty, deduplicated `[A-Za-z_][A-Za-z0-9_]*` identifiers; the method
   must be a public instance no-argument method that computes at least one
   non-stored field; metadata exposes `depends_context` on the field and
   `depends_context_methods` on the model; non-stored computes are re-evaluated
   on every read under the calling `Env`'s context, so changing those context
   keys recomputes the value.

### 2.9 Model-class CRUD overrides (`JDM-CRUD-001`)

A model class may declare public instance methods whose names are in
`CrudMethods.CANONICAL` (`create`, `write`, `unlink`, `read`, `search`,
`search_count`, `search_read`, `read_group`, `_read_group`,
`formatted_read_group`, `formatted_read_grouping_sets`, `name_get`,
`name_search`, plus parity helpers `copy`, `default_get`, `name_create`,
`fields_get`, `create_multi`, `onchange`). They receive the canonical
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
2. Canonical signatures follow `CrudMethods` and Odoo 20 contracts:
   `create(vals)` (1; Odoo 20 decorates `create` with `@api.model_create_multi`, accepts one map or a list of maps and returns a recordset; JDM accepts one map or a list and returns the created id or id list),
   `write(ids, vals)` (2; Odoo 20 `write(vals)` returns bool),
   `unlink(ids)` (1; Odoo 20 `unlink()` returns bool),
   `read(ids, fields[, load])` (2; Odoo 20 `read(fields=None, load='_classic_read')`),
   `search(domain, kw)` (2; Odoo 20 `search(domain, offset=0, limit=None, order=None)` is a high-level method documented not to be overridden — override `_search` instead),
   `search_count(domain, kw)` (2; Odoo 20 `search_count(domain, limit=None)` is high-level — override `_search`),
   `search_read(domain, fields, kw)` (3; `kw` carries `offset`/`limit`/`order`),
   `read_group(groupby, aggregates, domain, kw)` (4; Odoo 20 marks `read_group` `@typing.final` and overrides target `_read_group`; RPC/web positional `(domain, groupby, aggregates)` maps into the layer arguments; `kw` carries `having`/`offset`/`limit`/`order`),
   `formatted_read_group(groupby, aggregates, domain, kw)` (4; Odoo 20 `formatted_read_group` returns `read_group` rows with formatted date/datetime granularity labels; `kw` carries `order`/`offset`/`limit`/`active_test`),
   `formatted_read_grouping_sets(grouping_sets, aggregates, domain, kw)` (4; `grouping_sets` is a list of groupby lists and the result is one row list per grouping set),
   `_read_group(groupby, aggregates, domain, kw)` (4; Odoo 20 override target; the `read_group` base layer reaches the `_read_group` layer chain when declared and `read_group` entry points enter `_read_group` directly when only that layer exists),
   `name_get(ids)` (1; Odoo ≤16 legacy — use `display_name`/`_compute_display_name` in Odoo 20),
   `name_search(needle, domain, operator, limit)` (4; Odoo 20 default `operator='ilike'`, `limit=100`, returning `(id, name)` pairs; JDM returns row maps),
   `copy(ids, defaults)` (2; Odoo 20 `copy(default=None)` returns a recordset; JDM returns `List<Integer>`/`Number`),
   `default_get(fields)` (1, returns `Map`),
   `name_create(name)` (1, returns `List`; Odoo 20 returns `(id, display_name)`),
   `fields_get(requested[, attributes])` (1 or 2, returns `Map`),
   `create_multi(listOfMaps)` (1, returns `List<Integer>`; JDM alias — Odoo 20 has no `create_multi` method name),
   `onchange(ids, changes, field_names, fields_spec)` (4, returns `Map`; Odoo 20 web client calls `onchange([ids], changes, fieldNames, spec)`; the 3-argument `onchange(values, field_name, field_onchange)` layer is Odoo ≤16 compatibility only and `RecordAdapters` adapts calls between the four-argument and three-argument shapes in both directions; raw declarative `ModelDef.Builder.method` onchange layers keep the legacy three-argument shape and canonical calls are adapted to it).
   Java methods may use the ORM snake_case names or the camelCase aliases `searchCount`, `searchRead`, `readGroup`, `formattedReadGroup`, `formattedReadGroupingSets`, `nameGet`, `nameSearch`, `createMulti`, `copyRecord`, `defaultGet`, `nameCreate` and `fieldsGet`, which `CrudMethods.canonicalName` maps to the ORM layer name. `create` RPC/typed input accepts one map or a list of maps; the list shape enters the `create_multi` layer chain with `create` per-item fallback when no batch override exists (§3.4). Supported Java parameter types are the same as ordinary method layers (§2.4 rule 4), including typed `Record`/`ModelSet` and trailing `@Kwargs`. A four-parameter `name_search` override is canonical; a legacy three-parameter override is accepted for compatibility and `RecordAdapters` supplies `ilike` or drops the trailing operator when call arity differs.
3. Existing dispatchers (`MethodDispatcher`, `WebClientProtocol`,
   `Env.invoke`, `ModelSet.create`/`search`/`searchCount`/`read`/`write`/
   `unlink`/`nameGet`/`searchRead`/`readGroup`/`formattedReadGroup`/
   `formattedReadGroupingSets`/`nameSearch`) enter the layer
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
   previous layer or to the base ORM method (`Call.invokeSuper`). CRUD overrides are also subject to the existing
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
maps them to the existing `ModelDef.Builder` flags and `Registry.compose`
propagates them through extension/prototype resolution:

| Attribute (static) | `ModelDef` / `Model` field | Runtime behavior |
| :--- | :--- | :--- |
| `_transient = true` | `transientModel` | `_transient_vacuum` method, `create_date` defaulting, `transientVacuum` enforcement; `TransientModel` requires `_log_access = true` in Odoo 20 |
| `_transient_max_hours = n` / `_transient_max_count = n` | same (0 = no limit) | age/count vacuum limits; `_transient_max_hours` is a non-negative `double` in hours (Odoo 20 float), `_transient_max_count` a non-negative `int`; implies transient |
| `_immutable = true` | `immutable` | jodoo extension (not an Odoo 20 attribute): `Env.write` / `Env.unlink` reject with `IllegalArgumentException` |
| `_rec_names_search = {"name", "code"}` | `recNamesSearch` | `Env.nameSearch` searches all listed fields |
| `_log_access = true` | `logAccess` | Registry composes readonly stored `create_uid`/`write_uid` (`INTEGER`) and `create_date`/`write_date` (`DATETIME`); `Env` stamps them on create/write; extension declarations combine additively |
| `_sql_constraints = {new SqlConstraint(...)}` | `sqlConstraints` | named unique constraints over stored scalar fields; `Env` enforces them on create/write inside the transaction; extension declarations add constraints by name |

Rules:

1. `_transient_max_hours` MUST be a non-negative `double` (hours) and
   `_transient_max_count` MUST be a non-negative `int`; negative values fail
   compilation. `_rec_names_search` entries MUST match
   `[a-z_][a-z0-9_]*` and be unique; invalid entries fail compilation.
2. `_immutable = true` together with `_transient = true` or nonzero transient
   limits is rejected (`immutable model cannot be transient`).
3. Flags are merged from declaring and inheriting definitions through Registry composition; extension classes support additive contributions of `_rec_name`, `_description`, `_order`, `_log_access`, `_rec_names_search`, `_transient_max_hours`, `_transient_max_count` (only on an already-transient target), `_immutable`, `_parent_store` and `_sql_constraints` (not `_abstract`, `_transient`, `_table` or `_parent_name`). Conflicting singleton attributes (`_rec_name`, `_order`, `_description`) on the same target fail before publication; `_immutable` + `_transient`/limits and negative transient limits fail compilation. `_sql_constraints` constraints are validated at composition and enforced on create/write (rule 6).
4. `ModelIntrospector.models` and `ModelApiSchema` expose the same model
   metadata, including `transient`, `immutable`, `transient_max_hours`,
   `transient_max_count`, `rec_names_search`, `constraints`, `sql_constraints`
   and `annotations`; field metadata uses one shared capability projection so
   introspection, schema and `fields_get` report identical field keys (§2.13).
5. `_log_access = true` on a concrete (non-abstract) model composes four
   readonly stored audit fields when they are not already declared:
   `create_uid`/`write_uid` (`INTEGER`, labels `Created by`/`Last Updated by`)
   and `create_date`/`write_date` (`DATETIME`, labels `Created on`/`Last Updated on`);
   models without `_log_access` expose none. `Env.create` stamps
   `create_uid`/`write_uid` with the acting uid and `create_date`/`write_date`
   with the current UTC instant; `Env.write` with non-empty values stamps
   `write_uid`/`write_date` (empty writes leave them unchanged). Non-superuser
   callers passing any audit field to `create`/`write` fail with
   `IllegalArgumentException("<model>.<field> is readonly")`; superuser/sudo
   paths may pass explicit values, which are preserved, otherwise they are
   stamped with the acting uid/current time. `copy` skips audit fields so the
   copy receives fresh stamps; `getMetadata`, `fields_get`, `ModelIntrospector`
   and `ModelApiSchema` report the fields as `readonly` and `log_access = true`;
   extension declarations of `_log_access = true` enable the target model
   additively (uninstalling the extension reverts when no other declaration
   enables it). Existing required/compute/constraint/RPC behavior is unchanged.
6. `_sql_constraints` declares named `unique(fields)` constraints through static
   `SqlConstraint[]` or `ModelDef.Builder.sqlConstraint(name, fields, message)`;
   extension declarations add constraints by name. Constraint names MUST match
   `[a-z_][a-z0-9_]*`, fields MUST be non-empty, unique within a constraint,
   exist and be stored scalar/comparable fields; invalid declarations fail
   compilation/activation before publication. `Env.create` and `Env.write`
   enforce enabled constraints after stored computes and field constraints
   settle and before commit: a row whose constraint fields are all non-null
   conflicts when another row stores the same values (NULL components are
   distinct, matching SQL UNIQUE semantics), throwing
   `IllegalArgumentException` with the declared message (or
   `unique constraint <name> violated on <model>` when the message is empty)
   and rolling back all transaction/undo effects; writing a record with its
   own existing key succeeds. Concurrent writers are serialized per constraint
   by `Store.lockUnique` (transaction-scoped PostgreSQL advisory locks on JDBC,
   per-constraint locks in memory) before the exact conflict query, so no
   duplicate is committed across processes. `ModelIntrospector` and
   `ModelApiSchema` expose `sql_constraints` (`name`/`fields`/`message`).

### 2.12 Schema generation and declaration metadata (`JDM-SCHEMA-001`)

`jodoo.core.model.ModelApiSchema` generates stable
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
proxy, related), `json_schema`, `methods` (`kind`, layer `layers`, `modules`),
`constraints` (`fields`, `method`) and `sql_constraints` (`name`, `fields`,
`message`). The whole-registry document wraps models in a name-keyed `models`
map plus `generation`. Unknown models raise `IllegalArgumentException`.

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

`ModelApiSchema`, `jdm_model_schema`, `annotations`, `annotation_sources`, `kind` and `json_schema_dialect` are JDM-internal metadata contracts, not Odoo 20 API; the Odoo 20 counterparts are `fields_get`, `get_views`, `ir.model` and `ir.model.fields`. Odoo 20 `fields_get(allfields=None, attributes=None)` filters fields by field access (`has_field_access(field, 'read'/'write')`), adjusts `readonly` and filters metadata keys by `attributes`; `Env.fieldsGet` implements the same behavior (§2.13).

The RPC/webclient method `jdm_model_schema` returns
`ModelApiSchema.schema(env.reg, model)` for the addressed model. There is no
`/admin/jdm` HTML route and no `/admin` JSON `jdm_schema` action; schema
generation is read-only metadata projection and does not register methods,
mutate `ir.model*` or change `fields_get`.

---

### 2.13 Odoo ORM parity API

The `JDM-PARITY-*` requirements extend the JDM surface without adding a second
registry, dispatch path or metadata store; the requirement register and
permanent boundaries are in §9.4 and §9.2:

- **Declaration metadata**: static attributes `_description`,
  `_order`, `_parent_store`, `_parent_name`, `_log_access`, `_sql_constraints`, `_rec_names_search`;
  non-model superclass static `Field` inheritance with duplicate rejection;
  default ordering validated against stored/relational paths and applied by
  `Env` selection when `Query.order` is unset; `_parent_name` defaults to
  `parent_id`; `parentStore` validates a stored self-referential Many2one named
  by `_parent_name` (or `parent_id`), auto-adds stored `CHAR parent_path`
  and maintains subtree paths on create/write/unlink for the declared parent
  field; when `_parent_store` is unspecified, a model declaring `parent_path`
  plus a self-referential `parent_id` Many2one keeps the legacy inference;
  invalid or conflicting `_parent_name` declarations fail before publication.
  `_sql_constraints` is the
  JDM declarative unique-constraint form (Odoo ≤18 spelling); constraints are
  validated before publication and enforced by `Env` on create/write inside the
  active transaction with declared-message failures, full rollback and
  store-serialized concurrency safety. Odoo 20 replaces it
  with `models.Constraint`/`models.UniqueIndex` class attributes, whose arbitrary
  SQL/CHECK/FK/callable-message semantics are outside this contract (§9.2).
  Extension classes cannot change `_abstract`, `_transient`, `_table` or
  `_parent_name`. `_log_access` is opt-in (default `false`): when enabled on a
  concrete model, Registry composes readonly stored `create_uid`/`write_uid`/
  `create_date`/`write_date` fields that `Env` stamps on create/write and that
  only superuser/sudo paths may set explicitly; extension `_log_access`
  declarations combine additively.
- **Field descriptors**: `help`, `index`/`index(String kind)`, `copy`, `domain`/`domain(List)`,
  `context`, `related(path)`, `defaultMethod(name)`, `searchMethod(name)`, `OnDelete.SET_DEFAULT`
  (resolved through `defaultValue` / `defaultMethod`), `delegate()`,
  `fields.Priority()` (jodoo convenience factory, not an Odoo 20 field class),
  `fields.Properties()` (JSON-backed JDM adaptation of Odoo 20 `Properties`,
  which requires `definition` and a companion `PropertiesDefinition` field),
  and typed temporal/reference helpers
  `Record.getDate`/`setDate` (`LocalDate`), `getInstant`/`setInstant`
  (`Instant`) and `getReference`/`setReference` (`ReferenceValue`). New value
  singleton accessors require exactly one record and throw
  `IllegalStateException` naming the count for empty and multi-record sets;
  legacy `get`/`getRaw`/`set` keep first-record/empty-null/write-all behavior.
- **Metadata projection**: `ModelIntrospector.models`, `ModelApiSchema` and
  `fields_get` expose `description`, `order`, `parent_store`, `parent_name`,
  `log_access`, `transient_max_hours`, `transient_max_count`, `constraints`,
  `sql_constraints`, `kwargs_methods`, field `help`/`index`/`copy`/`domain`/
  `context`/`related`/`default_method`/`inverse_method`/`search_method`/
  `company_dependent`/`mask`/`reveal_groups`/`protect`/`key_id`/`srid`/
  `geometry_type`/`track`, the automatic `display_name` field metadata, and
  related metadata; synthesized `_log_access` audit fields
  (`create_uid`/`write_uid`/`create_date`/`write_date`) appear as readonly
  stored fields; `searchable`/`sortable`/`groupable` reflect supported field
  operations rather than storage. `Env.fieldsGet(model, requested, attributes)`
  follows Odoo 20 field access filtering: fields the caller cannot read are
  omitted, fields the caller cannot write report `readonly: true` through
  `AccessControl.writableFields` (default: the visible set; `AclService`: empty
  without model `write` permission), and a non-empty `attributes` list keeps
  only those metadata keys per field; the `fields_get(requested[, attributes])`
  method layer accepts one or two `List` parameters and delegates to
  `Env.fieldsGet` (`JDM-PARITY-SCHEMA-001`).
- **Commands**: `jodoo.core.orm.Command` provides `CREATE`, `UPDATE`, `DELETE`,
  `UNLINK`, `LINK`, `CLEAR`, `SET` factories and tuple parsing; `Env` executes
  commands in order for x2many writes/creates with inverse sync, existence
  validation, compute/constraint triggers and rollback, and rejects malformed
  codes, arity, mixings, scalar-field commands and foreign-Env/foreign-model
  targets with explicit `IllegalArgumentException`s. Odoo 20 command tuples are
  three-element `(code, id, values|ids)` values; Odoo `Command.link(id)` and
  `Command.set(ids)` take a single id/collection, while JDM factories accept
  variadic/list/record overloads and normalize x2many inputs from commands,
  dicts, recordsets, flat id lists and tuples.
- **Typed recordsets**: `Record<T>` adds `ensureOne`, `exists`,
  `filtered(Predicate)`, `filteredDomain`, `mapped`, `sorted`, `grouped`,
  `union`, `subtract`, `intersect`, `copy()`/`copy(Map)`, `fetch(String...)`,
  `set(Field, Command)`, `callKw`, `isNew`, `update(Map)`, `getMetadata`,
  `modified`, `flushRecordset`, `invalidateRecordset`, `hasAccess`/
  `checkAccess`, `hasFieldAccess`/`checkFieldAccess`, `hasGroup`, `sudo`,
  `withContext`, `withUser`, `withCompany` and `withEnv`; `ModelSet<T>` adds
  list `create`, `create(List<Map>)`, `newRecord([Map])`, `copy`, `defaultGet`,
  `nameCreate`, `fieldsGet`, `callKw` and `searchFetch` (List/Query).
  Operations preserve Env identity, model/class identity, order, ACL and
  override dispatch; mismatched operands fail explicitly. Odoo 20 pseudo-record
  `new(values)` is spelled `ModelSet.newRecord(values)`; pseudo-records are
  unsaved single-row overlays (`Record.isNew()` true, synthetic id `-1`) that
  validate values, relations and create field access, evaluate computed fields
  on read, preserve context across `withContext`/`sudo`/`withEnv`, and reject
  `write`/`unlink`/`call`/`copy`/`modified` and x2many commands while stored
  records reject `update`. `modified(fields)` marks fields and queues dependent
  stored computes, settled by `Env.flush`, `Record.flushRecordset` and
  `Env.flushRecordset`/`flushModel` (the JDM global flush boundary);
  `invalidateModel`/`invalidateRecordset` drop prefetched rows.
  `getMetadata()` returns per-record `id`, audit stamps (`null` when the model
  has no audit field), `xmlid` and `noupdate`. `hasAccess`/`checkAccess` and
  `hasFieldAccess`/`checkFieldAccess` enforce model, field and record ACL and
  accept `id`/`display_name`; `hasGroup(group)` is available on `res.users`
  through the `has_group` model layer, while environment `hasGroup` treats the
  superuser as a member of every existing `res.groups` xmlid. Environment
  helpers provide `ref`, `isSuperuser`, `isSystem`, `isAdmin`, `lang`/`tz`
  (context, then user, then `en_US`/`UTC`), `company`/`companies` (allowed
  company ids with default fallback) and `executeQuery`, which executes one
  parameterized statement on a SQL store cursor, rejects stacked or unsupported
  statements, requires a cursor (`IllegalStateException` on memory stores) and
  wraps SQL errors in `IllegalStateException`. `mapped(Function|String)` accepts
  callable/string paths with relational flattening; `sorted(Field|String|
  Function, boolean)` and `grouped(Field|String|Function)` preserve stable
  order with id tie-break and first-seen group key order. Recordset and
  environment switches preserve the Registry generation and store identity and
  fail explicitly when `withEnv` receives a different generation or store.
- **Copy and batch create**: `Env.copy`/`Record.copy`/`ModelSet.copy` copy
  stored fields per `Field.copy` (`Field.copy` defaults to `true`; o2m, related
  and computed fields default to `false`; `Char` fields named `name`/`x_name`
  copy with the Odoo `(copy)` suffix via `mark_as_copy`), skip `id`/audit/proxy/link fields, copy o2m
  children and `_inherits` delegates, apply defaults as overrides, and run in
  one transaction with full rollback. `Env.createMulti`/`ModelSet.create(List)`
  run one transaction preserving order, using per-item `create` overrides when
  no `create_multi` layer exists, and rejecting non-map items; Odoo 20 has no
  `create_multi` method name because `create` itself accepts a list under
  `@api.model_create_multi`.
- **Typed method adaptation**: `RecordAdapters` converts typed `Record<C>`
  parameters from single ids, id lists or same-Env records, and typed
  `ModelSet<C>` parameters from `null`, same-Env typed ModelSets or same-Env
  records (bare ids/lists are rejected for `ModelSet`); `@Kwargs` is a trailing
  `Map` parameter, `callKw` forwards named arguments, and `MethodDispatcher`/
  `RpcServer` reject kwargs on methods without `@Kwargs` rather than dropping
  them.
- **Field search methods and non-stored fields**: `Field.searchMethod(name)` /
  `FieldDef.searchMethod` (metadata `search_method` in introspection,
  `fields_get`, `ModelApiSchema` and `DeclarativeModelDefCodec`) references a
  public static method `(Env, String operator, Object value)` returning a
  `List<Object>` canonical domain. Invalid names fail at descriptor build,
  invalid signatures/returns fail at compilation and a missing method fails at
  activation. A direct domain leaf on the field evaluates the returned domain
  with the leaf operator/value (including `any`/`not any` subdomains over a
  relation), while dotted leaves whose final field declares `searchMethod`
  fail explicitly. Non-stored computed and related fields are evaluated exactly
  in domains, ordering and grouping on both Memory and JDBC paths, and SQL
  pushdown widens to exact evaluation whenever a search method or non-stored
  field is involved so results and counts agree across stores.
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
  and `ModelSet.onchange(ids, changes, fieldNames, fieldsSpec)` exposes the
  Odoo 20 four-argument facade (`ids` may be empty for a new record and
  `fieldNames`/`fieldsSpec` are optional; explicit `fieldNames` trigger
  `@Onchange` methods even with an empty `changes` map, and `ids` targets a
  stored row for stored-value reads). `@Onchange({"field", ...})` on public
  instance no-argument methods compiles to `ModelDef.onchangeMethods`
  (rejecting private/static/parameterized/empty/invalid/duplicate/CRUD-name
  declarations and unknown trigger fields before publication). Triggered
  methods run in deterministic method-map order, dependent expression and
  `computeMethod` computes refresh on changed or staged triggers, and an
  `onchange` method layer runs on top with `CrudMethods.invokeBase("onchange")`
  returning the staged base so `invokeSuper` composes; the canonical layer
  signature is `onchange(ids, changes, field_names, fields_spec)`, the legacy
  three-argument `onchange(values, field_name, field_onchange)` layer shape is
  accepted for Odoo ≤16 compatibility (`RecordAdapters` adapts both directions),
  and Odoo 20 web client calls `onchange([ids], changes, fieldNames, spec)`.
  ACL filters visible input and output value/domain leaves, and failures
  propagate without persisting or polluting later calls.
- **Domain operators**: `jodoo.core.expr.Domain` evaluates the Odoo 20 operator
  matrix over `List<Object>`/`Query` domains: equality/inequality (`=`, `!=`,
  where `null` matches unset values), ordering (`<`, `>`, `<=`, `>=`),
  `in`/`not in`, `like`/`not like`, `ilike`/`not ilike`, `=like`/`not =like`,
  `=ilike`/`not =ilike` (whole-value pattern match with `%`/`_`, no implicit
  substring wrapping), `=?` (`not b or a = b`), `child_of`/`parent_of`, and
  `access` (many2one or `id` field with `read`/`write`/`create`/`unlink`,
  checking the caller's model ACL and record rules). Nested
  `any`/`not any`/`any!`/`not any!` leaves evaluate a subdomain over relational
  paths (`x2many`/`many2one`, including dotted paths); the `!` variants bypass
  comodel record rules. Unknown operators, malformed leaves and invalid
  `any`/`access` operands raise `IllegalArgumentException` before evaluation.
  `jodoo.core.expr.Principal` carries the caller access/rule hooks implemented
  by `Env`; `Env.search`/`searchCount`/`searchRead`/`readGroup` evaluate field
  reads on the internal sudo view while passing the caller principal, and new
  operators widen JDBC candidate pushdown so Memory and JDBC agree. Dotted
  paths are validated against composed metadata before evaluation: every
  intermediate segment must be a relational field with a known comodel (stored,
  related and proxy fields are traversable through the ORM) and the final
  segment must name a field or the implicit `id`; unknown, non-relational or
  malformed segments raise `IllegalArgumentException`. Paths traverse up to
  `Store.MAX_DOT_HOPS` (16) relation hops, nested `any`/`not any` subdomains
  share the bounded domain nesting depth, and excessive input fails explicitly
  (`dotted path exceeds ...`, `domain nesting too deep`). Domains valid within
  the former three-hop limit keep their behavior; correlated JDBC
  `EXISTS`/`ORDER BY` pushdown supports the full bounded hop depth, and cases
  where pushdown cannot be exact (for example non-stored computed or related
  hops and leaves) widen so Memory and JDBC results always agree.
- **`read_group` temporal grouping**: group specifications support plain
  fields, Odoo 20 date/datetime granularities (`field:day`, `field:week`,
  `field:month`, `field:quarter`, `field:year`) and field-expression number
  properties written either as `field:property` or `field.property`
  (`year_number`, `quarter_number`, `month_number`, `iso_week_number`,
  `day_of_week`, `day_of_month`, `day_of_year`, and `hour_number`,
  `minute_number`, `second_number` for datetime fields). Granularity labels
  are deterministic (`YYYY-MM-DD`, week-start date, `YYYY-MM`, `YYYY Qn`,
  `YYYY`) and each granularity row carries a half-open `__range` pair (ISO
  dates for `DATE`, UTC instants for `DATETIME`); null group values keep a
  null `__range`. `DATETIME` values are interpreted in the context `tz`
  (valid IANA identifier honored, any invalid or missing value falls back to
  UTC) while `DATE` values ignore timezone; `week` starts on the active
  language's `res.lang.week_start` (default Sunday). `__domain` remains
  replayable through `search`/`search_count`: granularity groups use
  half-open range leaves, property groups use the corresponding
  `field.property` leaf, and null groups use `field = null`. Date/datetime
  number properties are also valid numeric domain leaves (for example
  `date_value.month_number = 1` or `datetime_value.hour_number = 13`),
  evaluated in the context timezone; unknown granularities/properties,
  non-date fields with temporal selectors and type-incompatible properties
  (for example `hour_number` on a `DATE` field) raise
  `IllegalArgumentException`. Memory and JDBC paths produce identical rows,
  ranges, counts, aggregates and domains. Odoo 20
  `field:property` grouping and `field.property` domain leaves are JDM
  adaptations of the same field-expression number properties.
- **`read_group` and `_read_group` layers**: Odoo 20 marks `read_group` final
  and routes overrides through `_read_group`; both are canonical CRUD override
  layers with `(groupby, aggregates, domain, kw)` arguments (RPC/web positional
  `(domain, groupby, aggregates)` maps into the same layer arguments).
  `ModelSet.readGroup` and RPC `read_group` enter the `read_group` layer when
  declared, whose base reaches the `_read_group` layer chain (or enter
  `_read_group` directly when only that layer exists), whose base runs the
  built-in grouping with the usual read ACL/domain/field checks;
  `invokeSuper` composes layers in order, RPC `_read_group` dispatches the same
  layer chain, and invalid `_read_group` declarations fail compilation.
- **`formatted_read_group` and `formatted_read_grouping_sets`**:
  `Env.formattedReadGroup` and `ModelSet.formattedReadGroup` return the same
  rows as `readGroup` except that date/datetime granularity group keys carry
  deterministic English labels (`Jan 1, 2024` for `day`, `Week 1, 2024` for
  `week` using the ISO week of the week-start label date, `January 2024` for
  `month`, `Q1 2024` for `quarter`, `2024` for `year`); null group labels stay
  null and number-property or plain groups stay unchanged. Ordering, paging,
  `__range`, `__domain`, `__count` and aggregates are computed from the machine
  labels before formatting, so formatted rows keep the same ordering and
  replayable domains as `read_group` and Memory/JDBC results agree.
  `formattedReadGroupingSets` takes a list of grouping sets (each a list of
  groupby expressions, including the empty set for the grand total) and returns
  one formatted row list per set in request order; a missing or empty grouping
  set list and null sets raise `IllegalArgumentException`. Both methods are
  typed (`Env`/`ModelSet`), CRUD-callable override layers
  (`formatted_read_group`, `formatted_read_grouping_sets`, with camelCase
  aliases) and RPC-dispatchable, apply the same read ACL checks as `read_group`,
  and reject malformed groupby expressions explicitly. `web_search_read` and
  `web_read_group` remain webclient protocol helpers outside this contract.
- **Odoo 20 display names**: every concrete model exposes the automatic
  non-stored `display_name` field computed by `_compute_display_name`
  (defaulting to the `_rec_name` field value or `model,id` when the record has
  no value or no rec_name field) and searchable through `_search_display_name`
  (defaulting to `_rec_names_search` fields or `_rec_name`, falling back to
  `id`). Both methods are overridable through method layers: `_compute_display_name`
  is a public instance method taking no parameters and returning a `String`;
  `_search_display_name` is a public static model method taking
  `(Env, String operator, Object value)` and returning a canonical domain
  `List<Object>`; invalid declarations fail compilation. `display_name` is
  readable through `read`/`searchRead` rows, typed `Record.displayName()`
  (singleton record, through the read chain), `fields_get`/introspection/schema
  metadata (`type: char`, `store: false`, `compute: true`,
  `compute_method: _compute_display_name`, `search_method: _search_display_name`,
  searchable/sortable/groupable), and works as a direct or dotted domain leaf,
  ordering field and grouping field. `name_get`/`nameGet` remain a legacy Odoo
  ≤16 compatibility alias that returns the same display names, and `name_search`
  builds its needle domain through `_search_display_name` (honouring
  `_rec_names_search` by default) so display-name search, `name_search` and
  relation subdomains agree.
- **Odoo 20 decorators**: context-dependent computes, unlink guards, RPC privacy
  and read-only calls map to `@depends_context`, `@ondelete(at_uninstall = ...)`,
  `@Private` and `@Readonly` in `jodoo.core.model`, validated before publication
  (`JDM-PARITY-METH-003`). `@Private` and `@Readonly` are enforced at the RPC
  boundary (`/jsonrpc` and `MethodDispatcher`); direct Java calls use the
  caller's `Env`, and `Env.readOnly()` provides the same read-only view
  explicitly.

## 3. Typed Recordset

### 3.1 `env.of(Class<T>)` and `ModelSet<T>`

```java
// Existing static helper stays unchanged: Env.of(CallContext).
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
    public List<Map<String, Object>> nameGet(List<Integer> ids) throws Exception; // legacy Odoo <=16; use display_name
    public List<Map<String, Object>> searchRead(List<Object> domain, String... fields) throws Exception;
    public List<Map<String, Object>> searchRead(Query query, String... fields) throws Exception;
    public List<Map<String, Object>> readGroup(List<String> groupby, List<String> aggregates, List<Object> domain) throws Exception;
    public List<Map<String, Object>> readGroup(Query query, List<String> groupby, List<String> aggregates) throws Exception;
    public List<Map<String, Object>> formattedReadGroup(List<Object> domain, List<String> groupby, List<String> aggregates) throws Exception;
    public List<Map<String, Object>> formattedReadGroup(Query query, List<String> groupby, List<String> aggregates) throws Exception;
    public List<List<Map<String, Object>>> formattedReadGroupingSets(List<Object> domain, List<List<String>> groupingSets, List<String> aggregates) throws Exception;
    public List<List<Map<String, Object>>> formattedReadGroupingSets(Query query, List<List<String>> groupingSets, List<String> aggregates) throws Exception;
    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain, String operator, int limit) throws Exception;
    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain, int limit, String operator) throws Exception; // legacy order
}
```

Rules (`JDM-RS-001`):

1. `env.of(type)` inspects the runtime static `_name` attribute of `type` (`jodoo.core.model.ModelAttributes.modelName`) to resolve the model name; it does not keep a global class map. A class without a static `_name` (including extension-only classes), or a model absent from `env.reg` (module not installed in this generation), fails with `IllegalArgumentException`.
2. The returned `ModelSet` and every recordset it creates are bound to the same `Env` instance: same uid, ACL, context, transaction state, and pinned Registry generation. `env.sudo()` or other Env views produce additional bound facades against the same generation.
3. `browse(ids)` creates a bound view without reading the store; ids are preserved in caller order. `ids` MUST be positive integers; non-positive ids fail with `IllegalArgumentException`.
4. `create(values)` creates a record using existing ORM validation, defaults, computes, constraints and ACL, returns a single-record `T` bound to the new id. It MUST enter the same CRUD override entry point as existing dispatchers when a model declares a `create` override, and use `Env.create` otherwise (`JDM-RS-002`). Batch creation via `create(List<Map>)` follows Odoo 20 `@api.model_create_multi` semantics (§3.4, `JDM-PARITY-RS-004`).
5. `search(domain)` and `search(Query)` return a recordset bound to all matching ids in result order; an empty result is a valid empty recordset, not `null`. They MUST honour existing CRUD `search` overrides through the same entry points used by `MethodDispatcher` / `WebClientProtocol`.
6. Typed operations MUST NOT bypass ACL, field groups, record rules, or pinning; every read and write goes through `Env`.
7. `searchRead`/`readGroup`/`formattedReadGroup`/`formattedReadGroupingSets`/`nameSearch` route through the same CRUD override chains and keyword maps as the RPC dispatchers, with `List<Object> domain` and `Query` overloads; they return copied row maps and raise `IllegalArgumentException` when an override returns a malformed result. `readGroup` takes `(groupby, aggregates, domain)` and enters the `read_group`/`_read_group` layer chain, while `formattedReadGroup` takes `(domain, groupby, aggregates)` and formats date/datetime granularity labels, and `formattedReadGroupingSets` returns one row list per grouping set; `nameSearch` follows Odoo 20's `(name, domain, operator, limit)` order with defaults `ilike`/`100` and returns row maps whose `id`/`name` entries correspond to Odoo's `(id, name)` pairs.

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
3. `get(field)` reads the first record of the recordset; an empty recordset returns `null` (consistent with `Call.get`). Before returning, the raw `Env` value is converted to the descriptor's `T` according to the §2.3 table. `get` reads through the CRUD `read` override chain, but when a read override is active for the model it bypasses the chain and reads directly through `Env` to prevent recursion; `getRaw(field)` always bypasses overrides. Odoo 20 raises on field access on an empty recordset and returns an empty recordset for unset relational fields; JDM's `null`/first-record behavior is a documented compatibility adaptation (`JDM-PARITY-RS-005`).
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

### 3.4 Typed parity operations

`Record<T>` and `ModelSet<T>` expose the parity operations in addition to the
base API above (requirement mapping in §9.4):

- `Record<T>`: `ensureOne()` (same singleton rule as `id()`), `exists()`,
  `filtered(Predicate<T>)`, `filteredDomain(List<Object>)`,
  `mapped(Field<F>)` (collects one field value per record; relational fields
  flatten to ids), `mapped(Function<T,R>)`/`mapped(String path)` (callable or
  field/dotted path with collection and relation flattening),
  `sorted(String order)`, `sorted(Field<?>|String|Function<T,?>, boolean reverse)`
  (stable, nulls last, id tie-break), `grouped(Field<K>|String|Function<T,K>)`
  (first-seen key and record order), `union`/`subtract`/`intersect`,
  `copy()`/`copy(Map<String,Object>)`, `fetch(String... fields)`,
  `callKw(method, args, kw)`, `set(Field<?>, Command)`, `write(Map)`,
  `unlink()`, `read(String...)`, `displayName()`, `nameGet()` (legacy; prefer `display_name`),
  `getDate`/`setDate`, `getInstant`/`setInstant`, `getReference`/`setReference`,
  `isNew()`, `update(Map<String,Object>)` (pseudo-records only),
  `getMetadata()`, `modified(String... fields)`, `flushRecordset()`,
  `invalidateRecordset()`, `hasAccess(String)`/`checkAccess(String)`,
  `hasFieldAccess(Field<?>|String, String)`/`checkFieldAccess(Field<?>|String, String)`,
  `hasGroup(String)` (on `res.users`), `sudo()`, `withContext(Map<String,Object>)`,
  `withUser(int)`, `withCompany(int|List<Integer>)` and `withEnv(Env)`.
- `ModelSet<T>`: `create(List<Map<String,Object>>)` (atomic batch),
  `newRecord([Map<String,Object>])` (unsaved pseudo-record replacing Odoo
  `new(values)`), `copy(List<Integer>[, Map])`, `defaultGet([List<String>])`,
  `nameCreate(String)`, `fieldsGet([List<String> attributes])`, `callKw`,
  `onchange(List<Integer> ids, Map<String,Object> changes,
  List<String> fieldNames, Map<String,Object> fieldsSpec)` (Odoo 20
  four-argument shape with `ids` empty for new records and nullable
  `fieldNames`/`fieldsSpec`; the convenience `onchange(values, fieldName)`
  adapts to it), `searchFetch(List<Object>|Query, String...)`; computed fields declare
  write-back with `Field.inverseMethod(String)` and `@Onchange({"field", ...})`
  methods use the ORM onchange core (§2.13).
- `Command` factories: `create(Map)`, `update(id, Map)`, `delete(id)`,
  `unlink(id)`, `link(ids...|List|Record)`, `clear()`,
  `set(ids...|List|Record)`, and `from(tuple)`; code constants
  `CREATE=0`, `UPDATE=1`, `DELETE=2`, `UNLINK=3`, `LINK=4`, `CLEAR=5`,
  `SET=6`. Odoo 20 command tuples are `(code, id, values|ids)`;
  `Command.link(id)` and `Command.set(ids)` accept a single id/collection,
  while the JDM factories add variadic/list/record overloads. x2many inputs
  normalize commands, dicts (new records), recordsets, flat id lists and tuples
  to the same ordered command stream.
- Typed method parameters and `@Kwargs`: a typed `Record<C>` parameter accepts a
  single id, a list of ids or a same-Env record; a typed `ModelSet<C>` parameter
  accepts `null`, a same-Env typed ModelSet or a same-Env typed Record (bare ids
  are rejected); a trailing `@Kwargs Map<String,Object>` receives named
  arguments through `callKw`/RPC, while non-empty kwargs on methods without
  `@Kwargs` raise an explicit error.
- `copy` semantics: stored fields are copied per `Field.copy` (`Field.copy`
  defaults to `true`; o2m, related and computed fields default to `false`;
  `Char` fields named `name`/`x_name` copy with the Odoo `(copy)` suffix via
  `mark_as_copy`), `id` and audit fields are skipped, o2m children are copied
  with their inverse link pointing to the new parent, m2m links are copied by
  default, `_inherits` delegates are copied, defaults override copied values,
  and any failure aborts the whole transaction (no partial copies).

## 4. Method Extension

### 4.1 Java `extends` versus `_inherit` extension

| Mechanism | Scope | Meaning |
| :--- | :--- | :--- |
| Java `extends` | Compile time, one parent | Type reuse and Java method inheritance; does not define an Odoo extension |
| `static _inherit = "target"` | Registry composition | In-place model extension: additive fields and method layers on `target` |
| Java `super.method()` | Java dispatch only | Calls the Java parent body directly; bypasses Registry layers |
| `invokeSuper(args)` | Registry method chain | Delegates to the previous layer of the composed model (`Call.invokeSuper`) |
| `record.call(...)` / `env.invoke` / RPC | Registry method chain | Starts at the outermost layer and traverses all addon layers |

Consequences (`JDM-EXT-001`):

1. An extension class (declaring static `_inherit` without its own `_name`, or a `_name` contained in `_inherit`) may extend `Record` directly or extend the target model class for Java-level reuse of helpers and static descriptors, but the Registry extension target is always `_inherit`'s target. There is no requirement that the extension class be a Java subclass of the target model class.
2. Because Java has single inheritance and cannot retroactively change a loaded class's parent, multiple addons extending the same model are composed by Registry method layers, not by Java `extends`.
3. `super.method()` and `@Override` are Java conveniences only. An extension that calls `super.method()` bypasses other addon layers and is not a valid substitute for `invokeSuper`; the specification and docs MUST state this boundary.
4. `invokeSuper` only works while a record is being executed through a registered layer. During a direct Java call no layer context exists and `invokeSuper` throws; use `call(...)` or `env.invoke(...)` when super delegation must run.
5. `@Override` is legal only when the extension class actually extends a Java parent declaring that method; it has no effect on Registry ordering.
6. Odoo private `_`-prefixed methods (`_compute_*`, `_check_*`, `_onchange_*`, `_inverse_*`, `_search_*`, `_unlink_*`) are still model methods that participate in Python MRO overriding. In JDM only public methods become layers; an overridable compute, constraint, inverse or helper method MUST therefore be declared `public` (the name may keep the `_` prefix).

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

1. Modules are processed in dependency installation order by `ModuleManager.defsFor`. For each module, its `ModelDef` contributions are appended to the generation.
2. Within one addon, existing contributions from `AddonCode.models()`, `extensions()` and `methods()` are processed first (unchanged). Java model-class contributions follow in the order returned by `AddonCode.modelClasses()`, then `manifest.toml` `model_classes` entries.
3. Each Java class is emitted as its own contribution in declaration-list order. Multiple extension classes in the same addon that define the same method therefore form a chain in list order; the later class is outer and its `invokeSuper()` reaches the earlier class. (Merging all method specs of one model into one builder, as the legacy `defsFor` loop does for `MethodSpec`, would overwrite same-named layers and MUST NOT be used across Java classes.)
4. `Registry.apply` appends same-named methods to the end of the composed model's method list; invocation starts at the last layer. `invokeSuper` moves to the previous layer; the bottom layer's `invokeSuper` reaches `env.invokeBase` only for base CRUD names, otherwise throws "no super layer".
5. If addon B and addon C both extend `demo.order` and B is installed before C, the chain for `action_confirm` is `[base, B, C]`; invoking starts at C, C's `invokeSuper` runs B, B's `invokeSuper` runs base. Java `extends` never changes this order.
6. Uninstall withdraws only the addon's own contributions (`ownedModels` includes new-model declarations (`_name`) and not extension targets); target model records survive extension uninstall, matching `ADDON-EXTENSION.md` §3.

### 4.4 Compatibility with `MethodKind`, `MethodSpec`, RPC and controllers

- The compiler emits `AddonCode.MethodSpec` entries with `RECORD` or `MODEL` (`MethodKind`) and an adapter implementing the existing `jodoo.core.meta.Method` interface. `MethodSpec` validation and CRUD-name kind rejection remain in force.
- `Model.invoke`, `Call`/`CallContext`, `MethodDispatcher`, `WebClientProtocol`, and `AddonRouter` are unchanged. Static `MODEL` methods consume no id list and no `self` reads; instance `RECORD` methods require a non-empty recordset; declared kinds travel through the existing `Layer` mechanism.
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
3. `AddonPackage.modelClasses(addon)` loads classes explicitly with `Class.forName` (same mechanism as `AddonPackage.code`). It does not scan jars, directories, or annotations on unlisted classes. The combined list is `AddonCode.modelClasses()` order followed by manifest `model_classes` order; duplicate classes or duplicate targets are rejected.
4. Each loaded class MUST extend `Record`, be concrete and have a public no-arg constructor; missing `_name`/`_inherit`, non-static or malformed attributes, invalid model/field name, or missing class fails module activation with a clear error. These checks run while `ModuleManager.defsFor` builds the candidate definitions, before `RegistryManager` publishes a generation, so the existing install/upgrade rollback path handles failures.
5. Non-Java addons continue to use `ModelSpec`/`ExtensionSpec`/`MethodSpec` directly; nothing requires a model class, and runtime/meta-model dynamic definitions remain untouched.

### 5.3 Registry generations and lifecycle (`JDM-META-002`)

- All model-class contributions are ordinary module definitions consumed by the existing `ModuleManager.defsFor` and published by `RegistryManager` as one immutable `Registry` generation. `Registry.compose` / `composeIncremental` are unchanged.
- A bound `Record`/`ModelSet` holds its `Env`, hence its pinned Registry generation; reinstalling/uninstalling an addon never mutates an in-flight recordset (invariant 10).
- `ownedModels` MUST include Java new-model names (from compiled `ModelSpec`s) so uninstall cleanup behaves like existing `ModelSpec` models; extension targets are never added.
- Method adapter class names and method bodies are never serialized into `ModelDef` / `ir.model*`. `DeclarativeModelDefCodec` continues to encode only declarative metadata and drop method layers; follower nodes load the same compiled Java classes from their addon classpath as they already do for `AddonCode`.
- `MetaModelMutations` and `DeclarativeModelDefCodec` see only `ModelDef`/`FieldDef`/`Constraint`; Java model classes add no new meta-model records. Declaration metadata is carried as inert `ModelDef.annotations` map entries (exposed by `ModelIntrospector.models` / `ModelApiSchema`); compute method names and method bodies are not serialized into `ir.model*` or `DeclarativeModelDefCodec` metadata.

### 5.4 Coexistence with existing declaration forms

| Form | Compatibility | Path |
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
3. **Pure JDK 17 and no code generation.** Only `java.lang.reflect` on explicitly listed classes and public members, the same mechanism used by `AddonPackage.code`. No `JavaCompiler`, no bytecode generation, no third-party library, no new runtime thread or service.
4. **WASM and browser impact is zero.** Model classes are server-side compiled Java only; the browser WASM kernel (`host/WasmBuild.java` → `addons/web/static/wasm`) and the JS client never load them. No new JS/CSS/XML assets, routes, or webclient payload keys are introduced.
5. **Hostile inputs fail cleanly.** Missing, non-static, null or wrong-typed static model attributes, invalid flag values, missing classes, non-`Record` classes, classes declaring neither `_name` nor `_inherit`, overloaded action methods, static CRUD declarations, invalid compute methods, wrong argument types and unbound `invokeSuper` produce explicit `IllegalArgumentException` / `IllegalStateException` errors; no `NullPointerException` or silent fallback.
6. **Existing tests and behavior stay green.** All existing `AddonCode` models/methods, dynamic model tests, meta-model codecs, registry sync and addon extension tests MUST pass unchanged after integration.

### 6.2 Known boundaries

- Direct Java method calls do not traverse Registry layers and cannot use `invokeSuper` (§4.2); use `call(...)`/`env.invoke(...)`/RPC for extension-aware dispatch.
- Java compute methods are public instance no-argument methods declared on the model class or inherited from a non-model Java superclass; they either return the computed value (with a return type compatible with the field) or return `void` and assign through `Record.set`/`Record.setRelated`. Void stored computes batch per flush; void non-stored computes batch per `Env.read`/`searchRead` batch (once per column for all selected ids); value-returning computes run per id. A value-returning or non-stored method runs with the recordset it receives (one id), while a void method receives the whole batch and may iterate `this`.
- Java compute method names and bodies, like all method layers, are not serialized into `DeclarativeModelDefCodec` / `MetaModelCodec`; follower nodes must load the same Java classes from their addon classpath.
- Extension classes accept additive model attributes except `_abstract`, `_transient`, `_table` and `_parent_name`; `_abstract` and `_transient` are fixed by the target model (Odoo 20 `_check_model_extension`). `_log_access` enables the `JDM-PARITY-DECL-004` audit-field behavior (opt-in, default `false`); `_sql_constraints` declares the `JDM-PARITY-DECL-005` unique constraints enforced by `Env` on create/write with store-serialized concurrency safety.
- `_sql_constraints` is the JDM declarative unique-constraint form (Odoo ≤18 spelling). Odoo 20 no longer reads `_sql_constraints`; it uses `models.Constraint`/`models.Index`/`models.UniqueIndex` class attributes whose names start with `_`, whose DB name is `{table}_{name}`, and whose definitions may be CHECK/FK/UNIQUE SQL with callable messages and conditional index definitions. Arbitrary SQL and non-unique constraint kinds are outside this contract (§9.2, §9.6).
- Odoo 20 APIs and field types that are not represented by the JDM surface are explicit boundaries: `name_get` (legacy Odoo ≤16; Odoo 20 uses `display_name`/`_compute_display_name`/`_search_display_name`), the 3-argument `onchange` form (legacy Odoo ≤16; Odoo 20 uses 4 arguments), `_immutable` (jodoo extension), `fields.Priority`/`fields.Geometry` (jodoo extensions; Odoo 20 has no such field classes), `fields.Properties` definition/`PropertiesDefinition` semantics (JDM maps it to JSON), `Many2oneReference`/`PropertiesDefinition`/`Id` field classes, dynamic `Selection`/`selection_add`/selection `ondelete`/`order_by_key`/`validate`/`group_expand`, `Float.digits` total digits and `min_display_digits`, `Char.size`/`trim` (server-side DB/import effects, not merely presentation), `Html.sanitize` options, `Binary`/`Image` `BinaryValue` and resize options, `Reference` model whitelist/recordset values, `Date`/`Datetime` Python date/datetime values and helper methods, recordset comparison/slicing operators, and the Odoo 20 model attributes `_table`, `_auto`, `_register`, `_sequence`, `_active_name`, `_fold_name`, `_check_company_auto`, `_allow_sudo_commands`, `_depends`, `_translate`, `_explanation` and `_clear_cache_*`.
- `ModelApiSchema` documents the composed Registry metadata as a JSON-friendly map/string with `kind`/`json_schema_dialect` and embeds standard JSON Schema payload schemas (`json_schema`, carrying `$schema`). Schema metadata is exposed only through the Java API and the `jdm_model_schema` RPC method, with no dedicated admin route. It is not an OpenAPI endpoint server and does not add a second meta-model store. `ModelApiSchema`, `jdm_model_schema`, `annotations`, `annotation_sources`, `kind` and `json_schema_dialect` are JDM-internal metadata contracts, not Odoo 20 API.
- Controller, server-action and AI-contribution declarations remain on `AddonCode` rather than model-class declarations.
- Odoo 20 `@api.depends_context`, `@api.ondelete(at_uninstall=...)`, `@api.private` and `@api.readonly` map to the JDM `@depends_context`, `@ondelete(at_uninstall = ...)`, `@Private` and `@Readonly` annotations (`JDM-PARITY-METH-003`); Odoo 20 `ir.access` merges ACLs and record rules internally, while JDM keeps `AccessControl` semantics as the contract (`JDM-PARITY-COMPAT-002`).

---

## 7. Requirements Index

The `JDM-PARITY-*` requirements of the Odoo ORM parity plan are indexed separately in §9.4.

| ID | Requirement |
| :--- | :--- |
| `JDM-NAMING-001` | The developer base class and declared model names MUST NOT share a Java simple name; the API resolves this as `jodoo.core.orm.Record<T>` plus static-declared model classes (`ModelAttributes`, `SqlConstraint`) (§P3). |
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

## 8. Resolved decisions

1. Naming resolution: `jodoo.core.orm.Record<T>` base plus static `_name`/`_inherit` model declarations (§P3).
2. Public instance CRUD-base methods on model classes compile as `UNDECLARED` layers and delegate through `invokeSuper`/`superWith` to `CrudMethods.invokeBase`; static CRUD declarations are rejected (§2.9).
3. Java compute methods (value-returning and void self-assigning), typed relation accessors and write helpers, static model flags, model-class constraints, `_inherits` delegation and schema generation are part of the API (§2.6–§2.12); direct Java calls still bypass layers, while compute methods support both returning values and writing their own field through `set` inside compute frames.
4. Read overrides are re-entrancy safe through an `Env` depth guard and `Record.getRaw`; CRUD/compound signature and parent-class compute resolution are validated at compilation; non-stored void computes batch per read; schema metadata uses `json_schema_dialect` while `json_schema` remains a standard JSON Schema and no admin JDM page route is exposed (§2.8–§2.12, §3).
5. Model classes declare Odoo-style static `_name` (`String`), `_inherit` (`String`/`String[]`) and `_inherits` (`Map<String,String>`) attributes; there are no `@Model`/`@Inherit` annotation classes, and missing, malformed or conflicting declarations fail activation (§2.2, §2.7 `JDM-API-003`).

---

## 9. Odoo ORM Parity

**Scope of this section:** the target Java API and runtime semantics required for JDM (`jodoo.core.model` + `jodoo.core.orm`) to be a complete Java-side replacement for the Odoo ORM model and recordset layer, together with the requirement register and phase mapping.

### 9.1 Goal and definition of parity

> **A Java addon author can express and operate on every Odoo 20 ORM model concept covered by §9.4 through typed JDM APIs, with the same observable semantics, without dropping to raw `Env`/`Map`/`List` calls for routine model work.**

"Complete" means every requirement in §9.4 is satisfied; concepts explicitly excluded in §9.2 are boundaries rather than parity gaps. It does NOT mean copying Odoo Python syntax or running Python code. Parity is defined over:

1. **Declarations**: model attributes, inheritance, field descriptors, field modifiers, computed fields, constraints, ordering, audit fields, unique constraints.
2. **Runtime behavior**: CRUD, domains, queries, grouping, x2many write commands, onchange, compute settlement, ondelete, inheritance/`_inherits`, context and multi-company, ACL, transactions and rollback.
3. **Typed ergonomics**: recordset algebra, copy, defaults, name helpers, batch create, metadata introspection, method dispatch and keyword arguments.

The register targets Odoo 20.0 semantics. Odoo ≤18 legacy APIs retained by JDM (`name_get`, `_sql_constraints`, the 3-argument `onchange` form) are documented as compatibility aliases, not as the Odoo 20 contract. Every requirement MUST be implemented as a projection onto the existing `ModelDef`/`FieldDef`/`Method`/`Registry`/`Env`/`Store` stack. No requirement may introduce a second Registry, a second meta-model, a second ORM runtime, or a parallel query engine.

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
| Webclient/RPC payloads remain compatible (`JDM-COMPAT-001`) | New capabilities are additive; changed defaults keep old behavior unless explicitly opted in (§9.4, `JDM-PARITY-COMPAT-001`) |
| Odoo 20 `models.Constraint`/`models.Index`/`models.UniqueIndex` class attributes with arbitrary SQL definitions (CHECK/FK/UNIQUE, callable messages, conditional indexes) | JDM keeps the Odoo ≤18 `_sql_constraints` attribute name with a `SqlConstraint[]` declarative unique-only form (`JDM-PARITY-DECL-005`); arbitrary SQL, non-unique constraints and index declarations are out of scope |
| Odoo 20 field classes and value representations: `Properties` with `definition`/`PropertiesDefinition`, `Many2oneReference`, `Id`, dynamic `Selection`/`selection_add`/selection `ondelete`/`order_by_key`/`validate`/`group_expand`, `Char.size`/`trim`, `Html.sanitize`, `Float.digits` total digits/`min_display_digits`, `BinaryValue`/`Image` resize, `Reference` whitelist/recordset, `Date`/`Datetime` Python objects and helper methods | Not represented by the JDM descriptor surface; JDM values remain the §2.3 Java representations. `fields.Priority`, `fields.Geometry`, `Mask`, `Protect`, `Track`, `Srid` are jodoo extensions; Odoo 20 has no `Priority`/`Geometry` field classes |
| Odoo 20 model attributes `_table`, `_auto`, `_register`, `_sequence`, `_active_name`, `_fold_name`, `_check_company_auto`, `_allow_sudo_commands`, `_depends`, `_translate`, `_explanation`, `_clear_cache_*`; `_immutable` is a jodoo extension | Storage/runtime attributes outside the JDM declaration surface; extension classes cannot change `_abstract`, `_transient` or `_table` (Odoo 20 `_check_model_extension`) |
| Odoo ≤18 legacy APIs `name_get`, `_sql_constraints`, 3-argument `onchange(values, field_name, field_onchange)` | Retained only as documented compatibility aliases; Odoo 20 uses `display_name`/`_compute_display_name`/`_search_display_name`, `models.Constraint`, and 4-argument `onchange(ids, changes, field_names, fields_spec)` |
| Odoo 20 `ir.access` (merged ACL/record-rule storage) | JDM keeps `AccessControl` and `Env` ACL semantics as the contract (`JDM-PARITY-COMPAT-002`) |

Out of scope for "ORM parity" (transport/UI concerns, not typed ORM API): view architecture, widgets, controllers, server actions, report rendering, and the asset pipeline. Field attributes `size`, `trim` and `sanitize` are server-side in Odoo 20 (`Char.size` affects the `varchar` column, `trim` affects imports and `Html.sanitize` filters values) and are explicitly excluded from this contract rather than treated as presentation-only. `web_search_read`/`web_read_group` are webclient protocol helpers; `formatted_read_group`/`formatted_read_grouping_sets` are Odoo 20 ORM methods and are in scope through `JDM-PARITY-QRY-004`.

### 9.3 Odoo-to-Java adaptation rules

Java has no `self`, decorators, dynamic attributes, arbitrary kwargs, or operator-overloaded recordsets. Parity therefore uses these fixed adaptations:

| Odoo ORM concept | JDM Java adaptation |
| :--- | :--- |
| Model class / `_name` | `static _name = "model.name"` class extending `Record<T>` |
| `_inherit` extension | `public static final String/String[] _inherit` on a plain or `_name`-declaring class, or Java class inheritance from a non-model base |
| `_inherits` delegation | `public static final Map<String,String> _inherits = Map.of("model.name", "link_field")` (`JDM-INHERITS-001`) |
| Recordset `self` | `this` inside a `Record<T>` subclass, or a `ModelSet<T>` from `env.of(Class)` |
| `@api.model` | `public static` model method whose first parameter is `Env` |
| `@api.depends` | `@depends({"dep1", ...})` on the public instance compute method (§2.8), `Field.computeMethod("method", "dep1", ...)` / expression `compute(expr, deps...)`; dependencies containing `id` are rejected as in Odoo 20 |
| `@api.constrains` | `@Constraint({"field", ...})` on a public instance method (simple field names only) |
| `@api.onchange` | `@Onchange({"field", ...})` on a public instance method (§9.4 `JDM-PARITY-ONCHANGE-001`) |
| `@api.depends_context` | `@depends_context({"key", ...})` on a public instance no-argument non-stored compute method; context-key changes recompute the value (§2.8, `JDM-PARITY-METH-003`) |
| `@api.ondelete(at_uninstall=...)` | `@ondelete(at_uninstall = true|false)` on a public instance no-argument `_unlink_if_*`/`_unlink_except_*` guard run before unlink; `at_uninstall = false` skips the guard during module uninstall (`JDM-PARITY-METH-003`) |
| `@api.private` | `@Private` on a public method; callable from Java/typed facades, rejected at the RPC boundary (`JDM-PARITY-METH-003`) |
| `@api.readonly` | `@Readonly` on a public non-write method; RPC calls run in a read-only `Env` view where creates, writes, unlinks, copies and non-read SQL fail explicitly (`JDM-PARITY-METH-003`) |
| `@api.model_create_multi` / batch `create(vals_list)` | Odoo 20 decorates `create` itself and accepts a dict or list; JDM `ModelSet.create(List<Map<String,Object>>)` and CRUD layer `createMulti`/`create_multi` alias (`JDM-PARITY-RS-004`) |
| `_order`, `_parent_store`, `_parent_name`, `_log_access`, `_description` | Static model attributes compiled to additive `ModelDef` metadata (`JDM-PARITY-DECL-003..007`) |
| `_sql_constraints` (Odoo ≤18) vs `models.Constraint` (Odoo 20) | JDM keeps `_sql_constraints`/`SqlConstraint[]` for declarative unique constraints; Odoo 20 `models.Constraint`/`UniqueIndex` arbitrary SQL is out of scope (§9.2) |
| Field `related`, `inverse`, `search`, `default`, `copy`, `delegate` | `Field.related(path)`, `Field.inverseMethod(name)` (distinct from existing o2m `inverse(String)`), `Field.searchMethod(name)`, `Field.defaultMethod(name)`, `Field.copy(boolean)`, `Field.delegate()` |
| Domain expressions and x2many command tuples | Existing `List<Object>` domain representation, `Query`, and typed `Command` factories (`JDM-PARITY-FIELD-004`); Odoo 20 `Domain` AST (`&`/`|`/`~`, `Domain.AND/OR/TRUE/FALSE`, `optimize`/`validate`) is adapted to the list/`Query` representation |
| Python kwargs / optional arguments | Trailing `@Kwargs Map<String,Object>` parameter on Java model methods and `callKw(...)` on typed facades (`JDM-PARITY-METH-001`) |
| Python recordsets as method parameters | Java `Record<C>`/`ModelSet<C>` parameters bound to the caller's `Env` (`JDM-PARITY-METH-001`) |
| `fields_get` metadata | `ModelSet.fieldsGet()` plus existing `ModelIntrospector` / `ModelApiSchema` projections (`JDM-PARITY-RS-003`, `JDM-PARITY-SCHEMA-001`); Odoo 20 field-access filtering is `JDM-PARITY-SCHEMA-001` |

Java naming rule: public static field identifier = ORM field name (existing rule, `JDM-FIELD-001`); Odoo snake_case names such as `partner_id` are legal Java identifiers and remain the canonical metadata names. New API names use Java camelCase with snake_case aliases where an Odoo method is overridable (`create_multi`/`createMulti`).

### 9.4 Requirement register

Each row states one normative requirement. Requirements MUST preserve the permanent boundaries in §9.2 and obey `JDM-PARITY-COMPAT-001`/`-002`.

#### 9.4.1 Declaration and model metadata

| ID | Odoo ORM capability | Normative requirement |
| :--- | :--- | :--- |
| `JDM-PARITY-DECL-001` | Model fields inherited through the Python class MRO | `ModelClassCompiler` MUST collect static `Field` descriptors declared on the model class and on every non-model Java superclass in the inheritance chain, in base-first declaration order; a field name declared more than once in the chain or shadowing an inherited field MUST fail activation before publication; methods inherited from non-model superclasses keep their existing layer behavior. |
| `JDM-PARITY-DECL-002` | `_inherit` can set model attributes | A class declaring static `_inherit` MUST accept the same non-structural static model attributes as a new-model declaration that the runtime supports (`_rec_names_search`, `_transient_max_hours`/`_transient_max_count` only when the target is already transient, `_immutable`, `_description`, `_order`, `_log_access`, `_parent_store`, `_sql_constraints`) and compile them as additive `ModelDef` extension metadata; conflicting values for an existing singleton attribute (`_rec_name`, `_order`, `_description`, flags) MUST be rejected before publication; `_abstract`, `_transient` (transientness), `_table` and `_parent_name` are fixed by the target model and MUST NOT be changed by an extension (Odoo 20 `_check_model_extension`). |
| `JDM-PARITY-DECL-003` | `_order` default ordering | Models MUST support a static `_order` attribute on model and extension classes and `ModelDef.Builder.order(String)`, validated at composition against existing stored, sortable fields/paths. Searches with no explicit `Query.order` MUST apply the model's default order (Odoo default and JDM fallback: `id` ascending); explicit `Query.order` overrides it. Memory and JDBC paths MUST produce identical ordering and deterministic id tie-breaks. |
| `JDM-PARITY-DECL-004` | `_log_access` and automatic `create_uid`/`write_uid`/`create_date`/`write_date` | Models MUST support a `logAccess` attribute/flag (`_log_access = true` / `ModelDef.Builder.logAccess(true)`), opt-in with default `false` preserving current behavior (`JDM-PARITY-COMPAT-001`); extension declarations combine additively. When enabled on a concrete model, Registry MUST compose the stored readonly fields `create_uid`/`write_uid` (`INTEGER`) and `create_date`/`write_date` (`DATETIME`) unless already declared, `Env` MUST stamp them on create (`create_uid`/`write_uid` = acting uid, `create_date`/`write_date` = current UTC instant) and on write with non-empty values (`write_uid`/`write_date` only), non-superuser callers passing audit fields to create/write MUST fail with `IllegalArgumentException`, superuser/sudo paths MUST be able to set explicit values (otherwise stamped), `copy` MUST skip audit fields, and introspection/`fields_get`/`ModelApiSchema`/`getMetadata` MUST expose them as readonly with `log_access = true`. Odoo 20 defaults `_log_access` to `_auto` (`true` on `Model`, `false` on `AbstractModel`) and requires it `true` on `TransientModel`; JDM keeps the change opt-in through the explicit declaration. |
| `JDM-PARITY-DECL-005` | `_sql_constraints` declarative database constraints (Odoo ≤18 spelling; Odoo 20 uses `models.Constraint`) | Models MUST support named declarative unique constraints through `ModelDef.Builder.sqlConstraint(...)` and a static `SqlConstraint[] _sql_constraints` array usable on model and extension classes (extension constraints combine additively by name). The supported declarative constraint type is `unique(fields)` on stored scalar/comparable fields; empty names/fields, duplicate names, duplicate fields within a constraint, and references to missing or non-stored/non-scalar fields MUST fail validation before publication. Enabled constraints MUST be enforced on create and write after stored computes/field constraints settle and before commit inside the existing transaction/undo boundary with the declared message (falling back to `unique constraint <name> violated on <model>` when empty), rolling back all effects on failure; rows with any NULL key component are distinct, self-writes succeed, and JDBC enforcement MUST serialize concurrent writers transactionally so no duplicate is committed across processes; introspection/schema MUST expose constraints. Odoo 20 no longer reads `_sql_constraints` and uses `models.Constraint`/`models.UniqueIndex` class attributes (names starting with `_`, DB name `{table}_{name}`, SQL definitions including CHECK/FK/UNIQUE, callable messages, conditional indexes); arbitrary SQL and non-unique constraints are explicitly outside this requirement (§9.2). |
| `JDM-PARITY-DECL-006` | `_parent_store = True` with maintained `parent_path` | Models MUST support explicit static `_parent_store` and `_parent_name` attributes on model classes and `ModelDef`. When `_parent_store` is true, the model MUST validate a stored self-referential `parent_id` (or `_parent_name`) many2one and ensure `parent_path` is part of effective metadata and maintained on create, parent change, and unlink; `child_of`/`parent_of` MUST use the materialized path consistently; invalid declarations (missing self-referential parent many2one, incompatible `parent_path`) MUST fail before publication. `_parent_name` defaults to `parent_id`; an unspecified `_parent_store` flag MUST preserve the existing `parent_path`-presence inference so current models keep working. |
| `JDM-PARITY-DECL-007` | `_description` model metadata | Models MUST accept an optional static `_description` string on model and extension classes and `ModelDef.Builder`; it is metadata-only and MUST appear in `ModelIntrospector` and `ModelApiSchema` without affecting runtime behavior. Odoo 20 defaults `_description` to `_name`; JDM may report the explicit value or that default without changing runtime behavior. |
| `JDM-PARITY-DISPLAY-001` | Automatic `display_name`, `_compute_display_name` and `_search_display_name` (replacement for legacy `name_get`) | Models MUST expose the automatic `display_name` field computed by `_compute_display_name` (defaulting to `_rec_name`/`id`) and searchable through `_search_display_name`; both methods MUST be overridable through method layers (public instance methods in JDM), `display_name` MUST be exposed in `fields_get`/introspection and typed `Record.displayName()`/row reads, and `name_get`/`nameGet` MUST remain only a documented legacy compatibility alias (Odoo ≤16; absent in Odoo 18–20). `name_search` MUST use `_rec_names_search`/`_search_display_name` consistently. |

#### 9.4.2 Field descriptors, types, and field-level behavior

| ID | Odoo ORM capability | Normative requirement |
| :--- | :--- | :--- |
| `JDM-PARITY-FIELD-001` | `related="path"` fields | `Field.related(String path)` MUST compile to `FieldDef` metadata and evaluate the dotted relation path through existing ORM/`Values`/`Expr` semantics. Non-stored related fields MUST read on demand; stored related fields MUST be recomputed when path dependencies change (through existing trigger/dependency machinery), MUST derive dependencies from the path, MUST default to readonly unless explicitly written, and MUST reject malformed paths, missing first-hop fields/comodels, or conflicting `compute`/`related` declarations at compile/activation time. Related fields over `_inherits` proxy fields follow proxy read/write rules. |
| `JDM-PARITY-FIELD-002` | Field attributes `help`, `index`, `copy`, `domain`, `context` | `Field`/`FieldDef` MUST support `help`, `index(boolean)`/`index(String kind)` (`btree`, `btree_not_null`, `trigram`), `copy(boolean)`, `domain(String)`/`List<Object>` and `context(String)` descriptors with these semantics: `help` is metadata; `index` is a storage hint with no uniqueness semantics; `copy` controls `Record.copy` (`JDM-PARITY-RS-002`); relation `domain` and `context` are metadata consumed by clients and schema and do not add server-side write rejection beyond existing relation existence/ACL. All five MUST be exposed through `ModelIntrospector`/`fields_get` and `ModelApiSchema`, and malformed attribute values MUST fail validation before publication. Odoo 20 `Char.size`/`trim` and `Html.sanitize` have server-side effects and are explicit non-goals (§9.2), not part of these attributes. |
| `JDM-PARITY-FIELD-003` | Typed temporal/reference/priority/properties values and factories | JDM MUST provide typed helpers without changing storage/wire formats: `Record` accessors converting `Date` ↔ `java.time.LocalDate` and `DateTime` ↔ `java.time.Instant` (null/empty stays null; malformed stored/input strings raise `IllegalArgumentException`; Odoo 20 values are Python `date`/naive-UTC `datetime` objects, so the Java representation is an adaptation), `fields.Priority()` mapping to a documented selection keyset (jodoo convenience factory; Odoo 20 has no `Priority` field class and uses `Selection`), `fields.Properties()` mapping onto the existing JSON/flexible-property contract (jodoo JSON-backed adaptation; Odoo 20 `Properties` requires `definition="container.definition_field"` and a companion `PropertiesDefinition` field with `list[dict]` read values, `copy=False` and `precompute=True`, whose full definition semantics are outside this contract), and typed `Reference` parse/format helpers (Odoo 20 `Reference` requires a model `selection` whitelist and returns a recordset; JDM keeps `"model,id"` string values). Existing `fields.Date()`/`DateTime()` descriptor Java types remain compatible. |
| `JDM-PARITY-FIELD-004` | x2many write commands (Odoo command tuples 0–6) | JDM MUST provide immutable typed command factories (`create`, `update`, `delete`, `unlink`, `link`, `clear`, `set`; codes 0–6) accepted by `Record.set`/`write`, `ModelSet.write`, create values, and existing list/map RPC inputs. `Env` MUST execute all commands in order under the existing transaction/undo/ACL/inverse-sync/ondelete/compute-trigger semantics, reject unknown codes, wrong arity, missing target ids, and cross-Env/model records with explicit errors, and remain exact between Memory and JDBC stores. Odoo 20 tuples are `(code, id, values|ids)`; `Command.link(id)`/`Command.set(ids)` take one id/collection, while JDM factories may add variadic/list/record overloads; x2many inputs normalize commands, dicts (new records), recordsets, flat id lists and tuples to the same ordered stream. |
| `JDM-PARITY-FIELD-005` | `ondelete` policies (`set null`, `restrict`, `cascade`; Selection `set default`/`set VALUE`/callable) | Odoo 20 `Many2one` `ondelete` supports `set null`, `restrict` and `cascade`; `Selection` `selection_add` `ondelete` supports `set null`, `cascade`, `set default`, `set VALUE` and callable policies. JDM MUST preserve those semantics for the corresponding descriptor surfaces and reject unsupported values; `OnDelete.SET_DEFAULT` on a many2one/related field is a jodoo extension rather than Odoo 20 `Many2one` semantics and MUST be documented as such. Cycle, ACL, undo/rollback and trigger behavior remain identical to existing `ondelete` paths. |
| `JDM-PARITY-FIELD-006` | Field `inverse` write-back for computed fields | JDM MUST add a distinct `Field.inverseMethod(String)` (and `FieldDef` metadata) for computed-field write-back, preserving existing `inverse(String)` o2m semantics. The referenced public instance method MUST be validated at compile/activation time; writing the computed field MUST invoke it with the assigned value under the existing Env transaction/undo/ACL boundary, prevent recursive re-entry into the same field write, and roll back all writes on failure. |
| `JDM-PARITY-FIELD-007` | Custom field `search` methods and domains on non-stored fields | JDM MUST support `Field.searchMethod(String)` referencing a public static model method `List<Object> method(Env, String operator, Object value)` (canonical domain return) and MUST make domains over non-stored computed/related fields evaluate exactly (no silent omission). Custom search methods MUST be validated at compile/activation, used by `search`/`searchCount`/`searchRead`/`readGroup`/`nameSearch` and relation domain checks, and MUST remain exact/pushdown-equivalent for Memory and JDBC paths; invalid method names/signatures/returns fail before publication. `fields_get` searchable/sortable/groupable flags MUST reflect the actual supported operations. |
| `JDM-PARITY-FIELD-008` | Callable field defaults (`default=lambda self: ...`) | JDM MUST support `Field.defaultMethod(String)` referencing a public static model method (leading `Env` parameter) returning a value compatible with the field. The method MUST be validated at compile/activation, run inside `Env` on create and `defaultGet` (respecting context `default_*` overrides and ACL field visibility), and its metadata name MUST be exposed by introspection/schema without serializing the method body (`§9.2`). |

#### 9.4.3 Recordset, CRUD, copy, batch and method dispatch

| ID | Odoo ORM capability | Normative requirement |
| :--- | :--- | :--- |
| `JDM-PARITY-RS-001` | Recordset algebra: `exists`, `filtered`, `filtered_domain`, `mapped`, `sorted`, `grouped`, union/intersection/difference, `ensure_one` | Typed facades MUST provide `ensureOne()`, `exists()`, `filtered(Predicate<T>)` (plus Odoo-style field-name/callable filtering), `filteredDomain(List<Object>)`, `mapped(Field<F>)` (plus Odoo-style callable/string paths with multi-hop relation traversal and relational flattening), `sorted(String)` (plus Odoo-style `sorted(key, reverse)`), `grouped(key)`, and `union`/`intersect`/`subtract` compatible with `RecordSet`. Operations MUST preserve Env identity, model identity, order, typed class, ACL, read-override dispatch rules and compute behavior; mismatched Env/model/class operands MUST raise explicit errors. Odoo 20 recordset comparison/slicing operators (`|`, `&`, `-`, `in`, `not in`, `<=`, `<`, `>=`, `>`, slicing) are documented Java adaptation boundaries (§6.2). |
| `JDM-PARITY-RS-002` | `copy(default=None)` | `Record.copy(Map<String,Object> defaults)` (plus `ModelSet` convenience if useful) MUST create a duplicated recordset through the existing CRUD/layer chain, copying stored data fields per `Field.copy` semantics (`Field.copy` defaults to `true`; o2m, related and computed fields default to `false`; `Char` fields named `name`/`x_name` copy with the Odoo `(copy)` suffix via `mark_as_copy`), excluding `id` and audit fields, honoring defaults as overrides, applying Odoo copy rules for o2m (child copies) and m2m/x2many (m2m links copied by default), checking ACL, running in one transaction with full rollback on failure, and working identically on Memory/JDBC. `copy` MUST be overridable as a model method layer (`JDM-PARITY-METH-002`). |
| `JDM-PARITY-RS-003` | `default_get(fields_list)`, `name_create(name)`, `fields_get(...)` | `ModelSet<T>` MUST expose typed `defaultGet(List<String>)`, `nameCreate(String)` and `fieldsGet()` (with optional `attributes` list) delegating to the existing ORM metadata semantics (ACL field visibility, i18n, context defaults) and routing through overridable model method layers (`JDM-PARITY-METH-002`); return shapes MUST match existing RPC payloads while typed values remain the same Java representations used elsewhere. Odoo 20 `name_create` returns `(id, display_name)`; JDM returns the equivalent two-element list. `fields_get(allfields=None, attributes=None)` MUST support the `attributes` filter and the Odoo 20 field read/write access filtering and `readonly` adjustment (`JDM-PARITY-SCHEMA-001`). |
| `JDM-PARITY-RS-004` | Batch create (`@api.model_create_multi` / `create(vals_list)`) | JDM MUST provide atomic batch creation: `Env.createMulti(model, List<Map<String,Object>>)`, `ModelSet.create(List<Map<String,Object>>)` returning a recordset of all created ids, RPC `create` accepting either one map (existing) or a list of maps (Odoo 19/20 shape), and a `createMulti`/`create_multi` model override layer with base fallback. Odoo 20 has no `create_multi` method name: `create(vals_list)` is decorated with `@api.model_create_multi` and accepts a dict or list; JDM's `create_multi` layer is an alias for that batch path. A batch MUST execute in one transaction/undo boundary (all created or none on failure), preserve creation order, honor single-record `create` overrides per item when no batch override is declared, support x2many commands, computes, constraints, unique constraints, automation and ACL exactly like single create, and reject non-map items cleanly. |
| `JDM-PARITY-RS-005` | Recordset singleton and multi-record consistency | New typed operations MUST NOT silently truncate multi-record sets: value-singleton accessors MUST throw `IllegalStateException` naming the record count, while multi-value access MUST use explicit `mapped`/row APIs. `ensureOne()` and `id()` MUST share the singleton rule; `get`/`getRaw`/`set` retain documented compatibility behavior (first-record read; write-all set) with explicit Javadoc, and tests MUST cover empty/single/multi sets for every new accessor. Odoo 20 field access on an empty recordset raises and unset relational fields return an empty recordset; JDM's `null`/first-record behavior is a documented compatibility adaptation. |
| `JDM-PARITY-RS-006` | `fetch(fields)` / `search_fetch(domain, fields, order)` caching conveniences | JDM SHOULD provide `Record.fetch(String... fields)` (prefetch into the existing read cache/override-safe path without persisting) and `ModelSet.searchFetch(List<Object>/Query, String... fields)` returning a typed recordset. They MUST use existing `Env` prefetch/read paths, preserve ACL/compute/read-override rules, and not introduce a second cache; if either API is omitted, the requirement remains unsatisfied. |
| `JDM-PARITY-RS-007` | Recordset/environment parity helpers (`grouped`, `new`, `update`, `get_metadata`, `modified`, flush/invalidate, access checks, environment properties) | JDM MUST provide the Odoo 20 recordset/environment helpers used by routine model work: `grouped(Field|String|Function)`, `ModelSet.newRecord([Map])`/`Record.update(Map)` on pseudo-records (`isNew()`, synthetic id `-1`, single-row overlay, validation and create ACL/field access, computed reads, context-preserving `withContext`/`sudo`/`withEnv`, rejection of `write`/`unlink`/`call`/`copy`/`modified` and x2many commands; stored records reject `update`), `getMetadata()`, `modified(fields)`, `Env.flushModel`/`flushRecordset`/`invalidateModel`/`invalidateRecordset`, `hasAccess(operation)`/`checkAccess(operation)`/`hasFieldAccess(field, operation)`/`checkFieldAccess(field, operation)` (model/field/record ACL, `id`/`display_name` accepted), `hasGroup(group)` on `res.users` through `has_group` (environment `hasGroup` treats superuser as member of every existing `res.groups` xmlid), recordset `sudo`/`withContext`/`withUser`/`withCompany`/`withEnv`, and environment `ref`/`isSuperuser`/`isSystem`/`isAdmin`/`lang`/`tz`/`company`/`companies`/`executeQuery`. `executeQuery` executes one parameterized statement on a SQL store cursor, rejects stacked or unsupported statements, fails explicitly when the store has no cursor and wraps SQL errors. They MUST preserve ACL, Env identity, pinned generation, existing dispatch behavior and documented Memory/JDBC equivalence. |
| `JDM-PARITY-METH-001` | Rich method arguments: recordsets, collections, nullable values, keyword/optional arguments | Model methods MUST accept all JSON-compatible values (nullable `String`/wrappers/`List`/`Map`/`Object`, numbers with checked narrowing to Java parameter types, booleans, lists, maps), plus typed `Record<C>`/`ModelSet<C>` parameters bound to the caller's `Env` (accepting a single id, id list, or matching typed record/recordset; rejects wrong model/Env). Java methods MUST express optional/named arguments through a trailing `@Kwargs`-annotated `Map<String,Object>` parameter (validated at compile time, forwarded from RPC `kw`); non-empty `kw` sent to a method without `@Kwargs` MUST fail explicitly rather than be dropped. Typed facades MUST expose `callKw(method, args, kw)`; positional `call`/`Env.invoke` remain. Overloads remain rejected, and Java's lack of overloads/default arguments MUST be documented as the adaptation boundary. |
| `JDM-PARITY-METH-002` | Model layers for overridable lifecycle/helper methods (`copy`, `default_get`, `name_create`, `fields_get`, `onchange`, batch `create`) | The canonical method-layer chain MUST cover the ten existing CRUD methods plus `copy`, `default_get`, `name_create`, `fields_get`, `onchange`, `_read_group` and batch create (`createMulti`/`create_multi`), with typed facade entry points, `invokeSuper`/base fallback, camelCase aliases, compile-time signature validation, generation-pinned dispatch and ACL entry points. Odoo 20 `read_group` is `@typing.final` and overrides target `_read_group`; `search`/`search_count` are high-level methods documented not to be overridden (override `_search`); `onchange` takes four arguments `(ids, changes, field_names, fields_spec)` (the three-argument form is Odoo ≤16 compatibility only); `name_get` is legacy and `display_name`/`_compute_display_name` is the Odoo 20 path (`JDM-PARITY-DISPLAY-001`). Existing CRUD argument/kw maps and `JDM-FIX-CRUD-001` behavior MUST remain unchanged. |
| `JDM-PARITY-METH-003` | Odoo 20 method decorators (`@api.depends_context`, `@api.ondelete`, `@api.private`, `@api.readonly`) | JDM MUST provide equivalents in `jodoo.core.model` validated before publication: `@depends_context({"key", ...})` on public instance no-argument compute methods bound to non-stored fields (keys non-empty, deduplicated `[A-Za-z_][A-Za-z0-9_]*`; context-key changes recompute the non-stored value; metadata exposes field `depends_context` and model `depends_context_methods`); `@ondelete(at_uninstall = true|false)` on public instance no-argument `_unlink_if_*`/`_unlink_except_*` guard methods run before unlink (throwing aborts and rolls back; `at_uninstall` is mandatory and `false` skips the guard during module uninstall while `true` keeps it); `@Private` on public methods (Java/typed calls allowed, RPC rejected with an explicit error); `@Readonly` on public methods other than write CRUD operations (RPC calls run in a read-only `Env` view sharing transaction state where `create`/`createMulti`/`write`/`unlink`/`copy` and non-read `executeQuery` fail explicitly). Metadata (`private_methods`, `readonly_methods`, `ondelete_methods`, method schema `private`/`readonly`/`at_uninstall`) MUST be exposed by introspection/schema and preserved by `DeclarativeModelDefCodec`; invalid declarations MUST fail compilation or activation before publication; all mechanisms MUST compose with method layers, ACL and transaction boundaries. |

#### 9.4.4 Domains, queries, and grouping

| ID | Odoo ORM capability | Normative requirement |
| :--- | :--- | :--- |
| `JDM-PARITY-QRY-001` | Full Odoo 20 domain operator set including `=like`, `not =like`, `=ilike`, `not =ilike`, `=?`, `any!`/`not any!` and `access` | `Domain` MUST implement and document the full Odoo 20 operator matrix: equality/inequality (`=`, `!=`), ordering (`<`, `>`, `<=`, `>=`), `in`/`not in`, `like`/`not like`, `ilike`/`not ilike`, `=like`/`not =like`, `=ilike`/`not =ilike`, `=?` (`a =? b` means `not b or a = b`), `child_of`/`parent_of`, `access` (many2one/`id` field access check with `read`/`write`/`create`/`unlink`), and nested `any`/`not any`/`any!`/`not any!` subdomains over x2many/relational paths (`any!`/`not any!` bypass comodel record rules). Odoo 20 `domains.py` has no geospatial operators; none are required. Invalid operator/operand arity MUST raise explicit errors. Memory and JDBC paths MUST agree on every operator (including null handling and case folding), verified by a shared conformance matrix. Odoo 20's immutable `Domain` AST (`&`/`|`/`~`, `Domain.AND`/`OR`/`TRUE`/`FALSE`, `Domain(field, op, value)`, `optimize`/`validate`/`iter_conditions`/`map_conditions`) is adapted to the JDM `List<Object>`/`Query` representation. |
| `JDM-PARITY-QRY-002` | `read_group` date/time granularity and range bounds | `read_group` MUST support Odoo 20 date/datetime granularity specifications (`field:day`, `field:week`, `field:month`, `field:quarter`, `field:year`), Odoo 20 field-expression number properties (`year_number`, `quarter_number`, `month_number`, `iso_week_number`, `day_of_week`, `day_of_month`, `day_of_year`, `hour_number`, `minute_number`, `second_number`), group labels, `__range` boundaries, and deterministic timezone handling from context (`tz`, default UTC; `tz` is honored only when it is a valid IANA timezone, otherwise Odoo logs a warning and falls back to UTC; `week` uses the language's `week_start` rather than a fixed Monday), in addition to existing `__count`/`__domain`/aggregates. Results MUST be identical between Memory and JDBC paths, date boundaries MUST be tested across month/year/quarter/timezone edges, and invalid granularities/fields MUST fail explicitly. |
| `JDM-PARITY-QRY-003` | Arbitrary dotted relation paths and nested domains | Dotted domain paths MUST be validated against composed metadata (fields, relations, proxies, related fields) and support the full traversable relationship depth permitted by metadata, not a hardcoded 3-hop limit. Evaluation and any SQL/JDBC pushdown MUST agree exactly, guard against cycles and excessive depth with explicit bounded errors, and preserve existing `MAX_DOT_HOPS`-compatible behavior for previously valid domains. |
| `JDM-PARITY-QRY-004` | `formatted_read_group` and `formatted_read_grouping_sets` | `formatted_read_group` and `formatted_read_grouping_sets` are Odoo 20 ORM methods (not merely webclient protocol helpers) and MUST be exposed as typed/CRUD-callable operations with grouping sets, formatted date/datetime granularity labels, `__range`/`__domain`/`__count` and aggregates, consistent with `read_group`/`_read_grouping_sets`. `web_search_read` and `web_read_group` remain webclient protocol helpers outside this requirement. |

#### 9.4.5 Onchange, schema, and compatibility

| ID | Odoo ORM capability | Normative requirement |
| :--- | :--- | :--- |
| `JDM-PARITY-ONCHANGE-001` | `@api.onchange` methods and programmatic onchange API | The onchange evaluation core MUST live in a layer accessible to `jodoo.core.orm` (e.g., `jodoo.core.orm.OnchangeService`) with the web service delegating to it and existing `/web/dataset/onchange` payloads unchanged. JDM MUST expose typed `ModelSet.onchange(List<Integer> ids, Map<String,Object> changes, List<String> fieldNames, Map<String,Object> fieldsSpec)` as the Odoo 20 contract (`onchange([ids], changes, fieldNames, spec)`, where `ids` may be empty for a new record and `fieldNames`/`spec` are optional) with a convenience `onchange(Map<String,Object> values, String fieldName)` adapting to that shape for staged-field callers (the three-argument `onchange(values, fieldNames, spec)` form without `ids` is Odoo ≤16 compatibility only), returning staged values and optional warning/domain maps, ACL-filtered, plus `@Onchange({"field", ...})` on public instance no-argument methods that read/write staged fields through typed `Record` accessors on a non-persisting overlay, without persisting, triggering automation, or bypassing ACL/undo; trigger fields and method declarations MUST be validated before publication, and multiple onchange layers MUST compose deterministically with existing method-layer order. |
| `JDM-PARITY-SCHEMA-001` | `fields_get` and schema reflect all ORM capabilities | `ModelIntrospector`/`fields_get` and `ModelApiSchema` MUST expose every new metadata item from this document (model attributes, field attributes, related/inverse/search/default method names, constraints, audit/order/parent-store flags, typed capabilities where relevant) without adding a second metadata store; `fields_get` MUST follow Odoo 20 field access filtering (fields the caller cannot read are omitted, fields the caller cannot write report `readonly: true`) (`JDM-PARITY-RS-003`). `ModelApiSchema`/`jdm_model_schema`/`annotation_sources`/`kind`/`json_schema_dialect` are JDM-internal schema contracts rather than Odoo 20 APIs (Odoo's equivalents are `fields_get`, `get_views`, `ir.model`/`ir.model.fields`); existing document shapes MUST remain compatible, and no `/admin/jdm` route or `jdm_schema` action may be added (`JDM-FIX-ADMIN-001`). |
| `JDM-PARITY-COMPAT-001` | Backward-compatible evolution | Every requirement MUST preserve existing public APIs and wire contracts (`JDM-COMPAT-001`) or document an explicit additive replacement (e.g., `inverseMethod` beside o2m `inverse`). Any behavior that changes defaults for existing models (notably audit fields/log access, copy behavior, order, searchability flags) MUST remain opt-in or be governed by a documented preference whose default preserves existing behavior; documentation and the change record MUST state the decision. Existing JDM feature scenarios and all core/addon tests MUST stay green. |
| `JDM-PARITY-COMPAT-002` | Architectural invariants | All parity behavior MUST flow through existing `ModelDef`/`FieldDef`/`Method`/`Registry`/`Env`/`Store`/`AccessControl` and `Call` dispatch (Odoo 20's unified `ir.access` model replacing `ir.model.access`/`ir.rule` is adapted through `AccessControl`, §9.2); no code generation, proxies, annotation processing, third-party dependencies, method-body serialization, new package cycles, or side stores. All reads/writes MUST be ACL-checked through `Env`, all failures MUST roll back within the existing undo/transaction boundary and leave Registry generations/data unchanged, and hostile inputs MUST fail with explicit `IllegalArgumentException`/`IllegalStateException` rather than NPE/panic. |

### 9.5 Requirement-to-phase mapping

| Phase | Name | Requirements |
| :--- | :--- | :--- |
| Phase 1 | Declaration and descriptor parity | `JDM-PARITY-DECL-001`, `JDM-PARITY-DECL-002`, `JDM-PARITY-DECL-003`, `JDM-PARITY-DECL-006`, `JDM-PARITY-DECL-007`, `JDM-PARITY-FIELD-002`, `JDM-PARITY-FIELD-003`, `JDM-PARITY-FIELD-005`, `JDM-PARITY-FIELD-008` |
| Phase 2 | Typed recordset, CRUD, x2many and method adaptation | `JDM-PARITY-RS-001`, `JDM-PARITY-RS-002`, `JDM-PARITY-RS-003`, `JDM-PARITY-RS-004`, `JDM-PARITY-RS-005`, `JDM-PARITY-RS-006`, `JDM-PARITY-RS-007`, `JDM-PARITY-FIELD-001`, `JDM-PARITY-FIELD-004`, `JDM-PARITY-METH-001`, `JDM-PARITY-METH-002`, `JDM-PARITY-METH-003`, `JDM-PARITY-DISPLAY-001` |
| Phase 3 | Query, domain and grouping parity | `JDM-PARITY-QRY-001`, `JDM-PARITY-QRY-002`, `JDM-PARITY-QRY-003`, `JDM-PARITY-QRY-004`, `JDM-PARITY-FIELD-007` |
| Phase 4 | Transactional behavior, onchange and schema closure | `JDM-PARITY-DECL-004`, `JDM-PARITY-DECL-005`, `JDM-PARITY-FIELD-006`, `JDM-PARITY-ONCHANGE-001`, `JDM-PARITY-SCHEMA-001`, `JDM-PARITY-COMPAT-001`, `JDM-PARITY-COMPAT-002` |

### 9.6 Resolved decisions

1. **Projection only**: every requirement extends existing metadata/runtime; no second Registry/ORM/query engine, no runtime codegen/dynamic proxies, no Python (§9.1, §9.2).
2. **Naming disambiguation**: existing o2m `Field.inverse(String)` keeps its meaning; computed-field write-back is `Field.inverseMethod(String)`. Model-level unique constraints are `SqlConstraint`/static `_sql_constraints` and `ModelDef.Builder.sqlConstraint` with `unique(fields)` only. Odoo 20 no longer reads `_sql_constraints` and declares `models.Constraint`/`models.UniqueIndex` class attributes (DB name `{table}_{name}`, arbitrary SQL, callable messages); that arbitrary-SQL surface is out of scope by design (§9.2), and `_sql_constraints` is kept as the documented Odoo ≤18-compatible spelling.
3. **Compatibility defaulting**: audit fields/log access, default order behavior, copy semantics and searchability changes remain opt-in or preference-gated so existing models and wire payloads keep current behavior unless explicitly enabled (`JDM-PARITY-COMPAT-001`).
4. **Method adaptation**: overloads remain rejected; optional/named arguments use a trailing `@Kwargs Map<String,Object>` parameter plus `callKw`; typed `Record`/`ModelSet` parameters bind to the caller's Env; RPC `kwargs` MUST NOT be silently dropped.
5. **Onchange layering**: evaluation core lives in `jodoo.core.orm.OnchangeService` (no `orm` → `web` dependency) with `jodoo.core.web.OnchangeService` delegating to it; `@Onchange` methods operate on a non-persisting writable-overlay typed record, `ModelSet.onchange(ids, changes, fieldNames, fieldsSpec)` is the Odoo 20 canonical entry (legacy three-argument `onchange` layers compose through `invokeSuper` over the staged base), and results return staged values plus optional warning/domain maps with ACL filtering and no automation/persistence side effects.
6. **Constraint scope**: `_sql_constraints` parity is limited to declarative unique constraints; arbitrary SQL execution is rejected by design (hostile-input and pure-JDK boundaries).
7. **Odoo 20 value and field-class boundaries**: Odoo 20 ORM values (Python `date`/naive-UTC `datetime`, recordsets for relational/reference fields, `list[dict]` for `Properties`, `BinaryValue` for binary/image, `Command` tuples) are adapted to JDM Java representations (`LocalDate`/`Instant`, `Record`/`ModelSet` or ids, JSON maps/lists, `"model,id"` strings, typed `Command` factories); field classes absent from Odoo 20 (`Priority`) or absent from JDM (`Many2oneReference`, `PropertiesDefinition`, `Id`, `Image`) and server-side field options (`Char.size`/`trim`, `Html.sanitize`, `Float.digits` total/min_display_digits, dynamic `Selection`/`selection_add`/`ondelete`, `Many2one`/`One2many`/`Many2many` Odoo-specific options) are documented boundaries (§6.2, §9.2), not silent parity gaps.
8. **Legacy API aliases**: Odoo ≤18 APIs (`name_get`/`nameGet`, three-argument `onchange`, `_sql_constraints`, `create_multi`) remain documented compatibility aliases only; the Odoo 20 canonical paths are `display_name`/`_compute_display_name`/`_search_display_name`, four-argument `onchange`, `models.Constraint` (out of scope) and `create` decorated with `@api.model_create_multi` (`createMulti`/`create_multi` JDM alias).
9. **Extension immutability and `_parent_name`**: extensions MAY add non-structural attributes (`_rec_name`, `_description`, `_order`, `_log_access`, `_rec_names_search`, `_transient_max_hours`/`_transient_max_count` only when the target is already transient, `_immutable`, `_parent_store`, `_sql_constraints`) and MUST NOT change `_abstract`, `_transient`, `_table` or `_parent_name` (Odoo 20 `_check_model_extension`); `_parent_name` is a supported model attribute defaulting to `parent_id` (`JDM-PARITY-DECL-006`).

## 10. Declarative ModelDef to JDM model class converter

`jodoo.core.module.JdmModelClassGenerator` projects declarative `ModelDef`
contributions — including JSON arrays encoded by `DeclarativeModelDefCodec` —
into compilable JDM model class Java source. It is an offline developer tool:
it never touches a `Registry`, `Store`, `Env`, or running addon, and `ModelDef`
remains the single IR (§1).

- `generate(ModelDef, Options)` and `generate(List<ModelDef>, Options)` return
  `GeneratedClass(modelName, className, source, warnings)`. Batch conversion
  assigns consistent class names and resolves intra-batch relations to typed
  `Class` references.
- `generateJson(String, Options)` decodes `DeclarativeModelDefCodec.encode` JSON
  and converts every entry.
- `Options` controls `packageName` (default `jodoo.addons.generated.models`),
  `comodelClasses` (model name → fully qualified Java class), `emitMethodStubs`
  (default `true`), and `strict` (default `false`: reject instead of warning).
- Static model attributes (`_name`, `_inherit`, `_inherits`, `_abstract`,
  `_transient`, `_transient_max_hours`, `_transient_max_count`, `_immutable`,
  `_rec_name`, `_rec_names_search`, `_description`, `_order`, `_parent_store`,
  `_parent_name`, `_log_access`, `_sql_constraints`) and every `FieldDef`
  modifier are emitted through the `fields.*` descriptor API. String-based
  relation factories (`fields.Many2one(String)`, `fields.One2many(String, String)`,
  `fields.Many2many(String)`) handle comodels without a Java class; mapped
  comodels emit typed `Class` references and imports.
- Declarative method metadata becomes annotated Java method stubs carrying
  `@Onchange`, `@depends`, `@depends_context`, `@Constraint`, `@Private`,
  `@Readonly`, `@ondelete(at_uninstall = ...)`, `@Kwargs`, and required
  compute/default/inverse/search method signatures. Stubs throw
  `UnsupportedOperationException` until the developer implements their bodies.
- Non-projectable metadata (Java method bodies, `annotations`,
  `annotation_sources`, `computeVoid`, canonical CRUD override bodies, invalid
  or unmapped comodel references) is reported in `warnings`, or fails conversion
  in strict mode. Compiling generated source through `ModelClassCompiler` yields
  an equivalent declarative `ModelDef` contribution.

Host CLI (Java habit, no Python runtime):

```bash
./run-tests.sh --quiet
# Encode declarative defs to JSON, then generate JDM model class sources:
./scripts/convert_model_def_to_jdm.sh \
    --input out/converted/defs.json --output out/converted/models \
    --package jodoo.addons.generated.models \
    --comodel res.partner=jodoo.addons.demo.models.DemoPartner
```

Use `--input -` to read JSON from stdin, `--no-stubs` to omit method stubs, and
`--strict` to fail on any diagnostic. Gherkin scenarios
`features/jdm_model_class_converter.feature` and BDD/unit tests verify the
source round-trip by compiling generated classes with `javac` and passing them
to `ModelClassCompiler.compile`.
