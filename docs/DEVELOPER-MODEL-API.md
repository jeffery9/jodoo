# Jodoo Developer Model API — Architecture & Specification

**Status:** Proposed design for review. No production code is changed by this document; the MVP may be implemented only after approval.

**Scope:** A typed, Odoo-like Java developer API for declaring models, fields and business methods, projecting onto the existing meta model and ORM runtime without introducing a second Registry, a second metadata model, or a second method dispatch path.

**Normative terms:** `MUST`, `MUST NOT`, `SHOULD`, and `MAY` carry their RFC 2119/8174 meaning. Requirement identifiers use the `JDM-*` prefix and are stable for later Gherkin/BDD mapping (§7).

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
- Java methods used as computed-field bodies; `FieldDef.compute` remains an `Expr` expression string in the MVP (`Env.java:682`, `Env.java:1729`).
- Typed relation wrappers (`Field<DemoPartner>` reading as a `DemoPartner` recordset); relational fields read and write integer ids in the MVP.
- Declarative constraints, server actions, controllers, or AI contributions through model-class annotations; those stay on `AddonCode`.

### P3. Blocking naming decision

The requested names `jodoo.core.model.Model` (base class) and `@Model` (annotation) cannot coexist in Java: two types with the same simple name cannot share a package, and importing both in the same compilation unit is a compile-time error. The developer base class also collides conceptually with the existing composed model `jodoo.core.meta.Model` (`src/jodoo/core/meta/Model.java:9`).

Recommended resolution for review:

- Keep `@Model` and `@Inherit` as the annotations.
- Name the developer base class `jodoo.core.model.Record<T extends Record<T>>`.

This preserves the requested `@Model("demo.order")` syntax, makes the recordset semantics explicit, and avoids a second `Model` type. The alternative (base class `Model<T>` plus renamed annotations such as `@ModelDef`) is possible but less readable at call sites. This decision MUST be settled before MVP implementation; the rest of this document uses the recommended names.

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

@Model / @Inherit class ─┐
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

### 1.3 Proposed components

| Component | Status | Responsibility |
| :--- | :--- | :--- |
| `jodoo.core.model.Record<T>` | Proposed | Developer base class: bound `Env` + recordset ids, typed `get`/`set`, iteration, `call`, `invokeSuper` |
| `jodoo.core.model.ModelSet<T>` | Proposed | `env.of(Class)` facade: `browse`, `create`, `search` |
| `jodoo.core.model.Field<T>`, `jodoo.core.model.fields` | Proposed | Immutable field descriptors and factory methods |
| `jodoo.core.model.Model`, `jodoo.core.model.Inherit` | Proposed | Model and extension annotations |
| `jodoo.core.model.ModelClassCompiler` | Proposed (internal) | Validates classes and compiles them to existing `ModelSpec` / `ExtensionSpec` / `MethodSpec` records |
| `Env.of(Class<T>)` | Proposed overload | Returns `ModelSet<T>` bound to the same `Env` |
| `AddonCode.modelClasses()` | Proposed default method | Ordered explicit list of model classes contributed by an addon |
| `manifest.toml` key `model_classes` | Proposed | Ordered class-name list for addons that do not implement `AddonCode` |
| `AddonPackage.modelClasses(addon)` | Proposed | Explicit class loading and validation for the two declaration sources |
| `ModuleManager.defsFor` integration | Proposed small extension | Appends compiled Java model-class contributions after existing addon contributions |

Nothing in the first three rows of §1.1 changes shape or semantics.

---

## 2. Developer Model API

### 2.1 Package and type layout

All developer-facing types live in package `jodoo.core.model`:

| Type | Kind | Purpose |
| :--- | :--- | :--- |
| `Record<T extends Record<T>>` | abstract class | Recordset-bound model base (see §P3 for naming) |
| `ModelSet<T extends Record<T>>` | final class | Typed facade for `browse` / `create` / `search` |
| `Field<T>` | final class | Immutable field descriptor |
| `fields` | final utility class | Static descriptor factories (`fields.Char()`, ...); lower-case name mirrors Odoo's `fields` namespace |
| `@Model` | annotation | Declares a new model class |
| `@Inherit` | annotation | Declares an in-place extension of an existing model |

### 2.2 `@Model` and `@Inherit`

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Model {
    String value();                       // model name: [a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*
    String recName() default "";          // optional _rec_name; empty means absent
    boolean abstractModel() default false;// Odoo AbstractModel / mixin
    String[] inherit() default {};        // prototype parents / mixins (ModelSpec.inherit)
}

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Inherit {
    String value();                       // target model name
    String recName() default "";          // optional rec_name override
}
```

Rules (`JDM-API-001`, `JDM-API-002`):

1. A compiled model class MUST be a public top-level or public static nested class, MUST extend `jodoo.core.model.Record` (directly or through another model class), and MUST expose a public no-argument constructor. The constructor is used only to create short-lived bound recordset views; it MUST NOT perform ORM operations.
2. A class MUST carry exactly one of `@Model` or `@Inherit`; both or neither is an activation error.
3. `@Model` classes map to an `AddonCode.ModelSpec` contribution (`AddonCode.java:70-94`) with `name = value()`, `recName`, `abstractModel`, `inherit` and compiled `FieldDef` fields.
4. `@Inherit` classes map to an `AddonCode.ExtensionSpec` (`AddonCode.java:102-126`) targeting `value()` with additive fields, plus `MethodSpec` layers for the target model. The extension class does not own the model and is never itself a recordset type for `env.of`.
5. Annotation values are validated by the existing patterns (`AddonCode.MODEL` / `AddonCode.METHOD`, `AddonCode.java:145-147`); invalid names fail activation with `IllegalArgumentException` before a Registry generation is published.
6. Model class instances are not entity POJOs and hold no persisted state. All business state is read and written through `Env`; instance fields on model classes are not supported across calls and SHOULD NOT be declared.

`transientModel`, `immutable`, `recNamesSearch` and `_inherits` delegation are not part of `ModelSpec` today; they remain available through the existing `AddonCode` / `ModelDef` builder paths and are not added to `@Model` in the MVP.

### 2.3 Field descriptors

```java
@Model("demo.order")
public class DemoOrder extends Record<DemoOrder> {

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
- The compiler scans only declared static fields of the class (`Class.getDeclaredFields()`): a static field whose type is `Field` is compiled with its own identifier as name; non-static fields and non-`Field` fields are ignored; an inherited static field is not re-registered on an `@Inherit` subclass.
- Field order follows `getDeclaredFields()` of the declaring class. Field order is presentation-only in jodoo (views and `ir.ui.view` define visible order); models MUST NOT rely on cross-JVM field declaration order.
- Every modifier maps 1:1 to an existing `FieldDef.Builder` method: `label`, `required()`, `readonly()`, `defaultValue(T)`, `selectionLabel(String key, String label)`, `compute(String expression, String... dependsOn)`, `store(boolean)`, `inverse(String)`, `digits(int decimalPlaces)`, `precision(String name)`, `currencyField(String field)`, `groups(String...)`, `companyDependent()`, `translate()`, `mask(String policy, String... revealGroups)`, `protect(String mode, String keyId)`, `track()`, `ondelete(OnDelete)`, `srid(int)`, `geometryType(String)`.
- `compute(...)` stores the existing `Expr` expression string and its `depends` list (`FieldDef.Builder.compute`, `FieldDef.java:274-280`); it does not reference a Java method in the MVP.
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
| `fields.Date()` | `String` | `DATE` | `String` | Stored string form; no `java.time` conversion in MVP |
| `fields.DateTime()` | `String` | `DATETIME` | `String` | Stored string form; no `java.time` conversion in MVP |
| `fields.Selection(String... keys)` | `String` | `SELECTION` | `String` | Labels via `.selectionLabel(key, label)` |
| `fields.Many2one(Class<? extends Record<?>> comodel)` | `Integer` | `MANY2ONE` | `Integer` or `null` | Comodel name from target `@Model` |
| `fields.One2many(Class<? extends Record<?>> comodel, String inverse)` | `List<Integer>` | `ONE2MANY` | `List<Integer>` | Sets `comodel` and `inverse` |
| `fields.Many2many(Class<? extends Record<?>> comodel)` | `List<Integer>` | `MANY2MANY` | `List<Integer>` | |
| `fields.Binary()` | `String` | `BINARY` | `String` | Existing runtime representation |
| `fields.Image()` | `String` | `IMAGE` | `String` | Existing runtime representation |
| `fields.Json()` | `Object` | `JSON` | `Object` | Maps/lists/scalars |
| `fields.Geometry()` | `String` | `GEOMETRY` | `String` | WKT string as produced by `GeoGeometry` |
| `fields.Reference()` | `String` | `REFERENCE` | `String` | `"model,id"` notation |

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
2. Synthetic and bridge methods, `Object` methods, and methods inherited from `Record` or a Java parent class are never registered. Only `getDeclaredMethods()` of the annotated class is scanned.
3. Public methods whose names are in `CrudMethods.BASE` (`create`, `write`, `unlink`, `read`, `search`, `search_count`, `search_read`, `read_group`, `name_get`, `name_search`; `CrudMethods.java:40-42`) are rejected in the MVP. CRUD overrides continue through existing `AddonCode.methods()` / `MethodSpec` lambdas (`AddonCode.java:140-141`).
4. Instance methods receive the positional `args` of the method layer converted to their declared parameter types. Supported parameter types: `String`, `boolean`/`Boolean`, `int`/`Integer`, `long`/`Long`, `double`/`Double`, `List<?>`, `Map<String, Object>`, `Object`. Arity MUST match exactly; there is no keyword-argument expansion or optional-parameter synthesis in the MVP. A non-numeric or non-convertible argument fails with `IllegalArgumentException`.
5. A `MODEL` static method's first parameter is always `Env` and is supplied by the adapter; remaining parameters follow rule 4. `MethodKind.MODEL` dispatch already normalizes the recordset to empty (`Model.java:58-61`) and forbids `self` field reads on `Call` (`Call.java:111-115`).
6. Return values are passed through unchanged. A `void` method returns `null`. `InvocationTargetException` is unwrapped and the original exception is propagated to the caller.
7. Business methods that must respect all addons' extensions are invoked through layer dispatch (`record.call("action_confirm", args)`, `env.invoke(...)`, JSON-RPC, controllers). A direct Java call is defined in §4.2.

### 2.5 Example (declaration)

```java
@Model("demo.order")
public class DemoOrder extends Record<DemoOrder> {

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

---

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
}
```

Rules (`JDM-RS-001`):

1. `env.of(type)` inspects the runtime `@Model` annotation of `type` to resolve the model name; it does not keep a global class map. A class without `@Model` (including `@Inherit` classes), or an annotated model absent from `env.reg` (module not installed in this generation), fails with `IllegalArgumentException`.
2. The returned `ModelSet` and every recordset it creates are bound to the same `Env` instance: same uid, ACL, context, transaction state, and pinned Registry generation (`Env` constructors `Env.java:353-355`). `env.sudo()` or other Env views produce additional bound facades against the same generation.
3. `browse(ids)` creates a bound view without reading the store; ids are preserved in caller order. `ids` MUST be positive integers; non-positive ids fail with `IllegalArgumentException`.
4. `create(values)` creates a record using existing ORM validation, defaults, computes, constraints and ACL, returns a single-record `T` bound to the new id. It MUST enter the same CRUD override entry point as existing dispatchers when a model declares a `create` override, and use `Env.create` otherwise (`JDM-RS-002`).
5. `search(domain)` and `search(Query)` return a recordset bound to all matching ids in result order; an empty result is a valid empty recordset, not `null`. They MUST honour existing CRUD `search` overrides through the same entry points used by `MethodDispatcher` / `WebClientProtocol`.
6. Typed operations MUST NOT bypass ACL, field groups, record rules, or pinning; every read and write goes through `Env` (`Env.java:617-665`, `Env.java:736-813`).

### 3.2 Recordset base API

```java
public abstract class Record<T extends Record<T>> implements Iterable<T> {
    public final Env env();
    public final List<Integer> ids();          // immutable snapshot
    public final int id();                     // exactly one id, else IllegalStateException
    public final int count();
    public final boolean isEmpty();

    public final <F> F get(Field<F> field);    // first record; null on empty
    public final <F> void set(Field<F> field, F value); // all records

    public final Object call(String method, Object... args) throws Exception;
    protected final Object invokeSuper(Object... args) throws Exception;

    @Override public final Iterator<T> iterator();
}
```

Rules (`JDM-RS-003`):

1. `ids()` returns an immutable list snapshot; the recordset itself is immutable. `count()` and `isEmpty()` agree with `ids()`.
2. `id()` requires exactly one id and follows Odoo `ensure_one` semantics; multi-record and empty recordsets throw `IllegalStateException`.
3. `get(field)` reads the first record of the recordset; an empty recordset returns `null` (consistent with `Call.get` at `Call.java:41-44`). Before returning, the raw `Env` value is converted to the descriptor's `T` according to the §2.3 table.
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

## 4. Method Extension

### 4.1 Java `extends` versus `@Inherit`

| Mechanism | Scope | Meaning |
| :--- | :--- | :--- |
| Java `extends` | Compile time, one parent | Type reuse and Java method inheritance; does not define an Odoo extension |
| `@Inherit("target")` | Registry composition | In-place model extension: additive fields and method layers on `target` |
| Java `super.method()` | Java dispatch only | Calls the Java parent body directly; bypasses Registry layers |
| `invokeSuper(args)` | Registry method chain | Delegates to the previous layer of the composed model (`Call.invokeSuper`, `Call.java:100-109`) |
| `record.call(...)` / `env.invoke` / RPC | Registry method chain | Starts at the outermost layer and traverses all addon layers |

Consequences (`JDM-EXT-001`):

1. An `@Inherit` class may extend `Record` directly or extend the target model class for Java-level reuse of helpers and static descriptors, but the Registry extension target is always the `@Inherit` value. There is no requirement that the extension class be a Java subclass of the target model class.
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
3. Each Java class is emitted as its own contribution in declaration-list order. Multiple `@Inherit` classes in the same addon that define the same method therefore form a chain in list order; the later class is outer and its `invokeSuper()` reaches the earlier class. (Merging all method specs of one model into one builder, as the legacy `defsFor` loop does for `MethodSpec`, would overwrite same-named layers and MUST NOT be used across Java classes.)
4. `Registry.apply` appends same-named methods to the end of the composed model's method list (`Registry.java`); invocation starts at the last layer. `invokeSuper` moves to the previous layer; the bottom layer's `invokeSuper` reaches `env.invokeBase` only for base CRUD names (`Call.java:105-108`), otherwise throws "no super layer".
5. If addon B and addon C both extend `demo.order` and B is installed before C, the chain for `action_confirm` is `[base, B, C]`; invoking starts at C, C's `invokeSuper` runs B, B's `invokeSuper` runs base. Java `extends` never changes this order.
6. Uninstall withdraws only the addon's own contributions (`ownedModels` includes `@Model` models and not `@Inherit` targets, `ModuleManager.java:333-340`); target model records survive extension uninstall, matching `ADDON-EXTENSION.md` §3.

### 4.4 Compatibility with `MethodKind`, `MethodSpec`, RPC and controllers

- The compiler emits `AddonCode.MethodSpec` entries with `RECORD` or `MODEL` (`MethodKind.java`) and an adapter implementing the existing `jodoo.core.meta.Method` interface. `MethodSpec` validation and CRUD-name kind rejection remain in force (`AddonCode.java:133-142`).
- `Model.invoke` (`Model.java:52-64`), `Call`/`CallContext`, `MethodDispatcher`, `WebClientProtocol`, and `AddonRouter` are unchanged. Static `MODEL` methods consume no id list and no `self` reads; instance `RECORD` methods require a non-empty recordset; declared kinds travel through the existing `Layer` mechanism.
- RPC callers see the Java method under its Java method name with the same argument list contract minus the injected `Env`; controllers and view buttons calling `env.invoke` work unchanged. No new protocol fields or dispatch tables are added.
- The `AddonCode.MethodSpec` validated name regex and method kind rules apply to Java methods; invalid names, overloads and CRUD base overrides fail activation before generation publication.

---

## 5. Metadata Integration

### 5.1 Java class to IR conversion (`JDM-META-001`)

For each explicitly declared class, `ModelClassCompiler` performs:

| Source | Intermediate record | IR contribution |
| :--- | :--- | :--- |
| `@Model("demo.order")` class | `AddonCode.ModelSpec(name, recName, fields, abstractModel, inherit)` | `ModelDef.define(module, name)` with fields, `recName`, mixin flag, parents |
| `@Inherit("demo.order")` class | `AddonCode.ExtensionSpec(target, recName, fields, constraints=empty)` | `ModelDef.extendFor(module, target)` with additive fields |
| static `Field<T>` on class | `FieldDef.of(fieldName, type)` applying descriptor modifiers | element of the `ModelSpec`/`ExtensionSpec` field list |
| public instance/static method | `AddonCode.MethodSpec(model, methodName, adapter, RECORD or MODEL)` | method layer on `ModelDef` extension |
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
4. Each loaded class MUST extend `Record`, be concrete and have a public no-arg constructor; missing annotation, both annotations, invalid model/field name, or missing class fails module activation with a clear error. These checks run while `ModuleManager.defsFor` builds the candidate definitions, before `RegistryManager` publishes a generation, so the existing install/upgrade rollback path handles failures.
5. Non-Java addons continue to use `ModelSpec`/`ExtensionSpec`/`MethodSpec` directly; nothing requires a model class, and runtime/meta-model dynamic definitions remain untouched.

### 5.3 Registry generations and lifecycle (`JDM-META-002`)

- All model-class contributions are ordinary module definitions consumed by the existing `ModuleManager.defsFor` and published by `RegistryManager` as one immutable `Registry` generation. `Registry.compose` / `composeIncremental` (`Registry.java:130-170`) are unchanged.
- A bound `Record`/`ModelSet` holds its `Env`, hence its pinned Registry generation; reinstalling/uninstalling an addon never mutates an in-flight recordset (invariant 10).
- `ownedModels` (`ModuleManager.java:333-340`) MUST include Java `@Model` names (from compiled `ModelSpec`s) so uninstall cleanup behaves like existing `ModelSpec` models; `@Inherit` targets are never added.
- Method adapter class names and method bodies are never serialized into `ModelDef` / `ir.model*`. `DeclarativeModelDefCodec` (`DeclarativeModelDefCodec.java:24-28`) continues to encode only declarative metadata and drop method layers; follower nodes load the same compiled Java classes from their addon classpath as they already do for `AddonCode`.
- `MetaModelMutations` and `DeclarativeModelDefCodec` see only `ModelDef`/`FieldDef`/`Constraint`; Java model classes add no new meta-model records or API surfaces.

### 5.4 Coexistence with existing declaration forms

| Form | Status after MVP | Path |
| :--- | :--- | :--- |
| `@Model` / `@Inherit` Java classes | New default developer surface | compiler → `ModelSpec`/`ExtensionSpec`/`MethodSpec` → `ModelDef` |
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
2. **No changes to `ModelDef`, `FieldDef`, `Method`, `MethodKind`, `Call`, `Registry`, `RegistryManager`, `MetaModelMutations`, `DeclarativeModelDefCodec`, `RPC` or `WebClientProtocol` semantics.** The only existing-type additions are `AddonCode.modelClasses()`, `AddonPackage.modelClasses(...)`, `Env.of(Class)`, and the `ModuleManager.defsFor` / `ownedModels` integration points.
3. **Pure JDK 17 and no code generation.** Only `java.lang.reflect` on explicitly listed classes and public members, the same mechanism used by `AddonPackage.code` (`AddonPackage.java:491-499`). No `JavaCompiler`, no bytecode generation, no third-party library, no new runtime thread or service.
4. **WASM and browser impact is zero.** Model classes are server-side compiled Java only; the browser WASM kernel (`host/WasmBuild.java` → `addons/web/static/wasm`) and the JS client never load them. No new JS/CSS/XML assets, routes, or webclient payload keys are introduced.
5. **Hostile inputs fail cleanly.** Invalid annotation values, missing classes, non-`Record` classes, multiple annotations, overloaded action methods, CRUD-base action methods, wrong argument types and unbound `invokeSuper` produce explicit `IllegalArgumentException` / `IllegalStateException` errors; no `NullPointerException` or silent fallback.
6. **Existing tests and behavior stay green.** All existing `AddonCode` models/methods, dynamic model tests, meta-model codecs, registry sync and addon extension tests MUST pass unchanged after integration.

### 6.2 Known boundaries of the MVP

- Computed fields are expression-based (`Expr`) only; Java compute methods and method-reference computes are deferred (`Env.java:682`, `Env.java:1729`).
- Relational field typed values are ids (`Integer` / `List<Integer>`), not comodel recordset instances; a typed relation API is deferred.
- CRUD base overrides (`create`, `write`, `unlink`, `read`, `search`, ...) are not declared as public Java methods on model classes in the MVP; use existing `AddonCode.methods()` with `MethodSpec` lambdas (`AddonCode.java:129-143`).
- Direct Java method calls do not traverse Registry layers and cannot use `invokeSuper` (§4.2); use `call(...)`/`env.invoke(...)`/RPC for extension-aware dispatch.
- `@Model` does not add attributes for `transientModel`, `immutable`, `recNamesSearch` or `_inherits`; those remain on existing `ModelDef`/`AddonCode` paths.
- No JSON-schema/API-doc generation or `ir.model` annotation metadata beyond what existing `ModelSpec`/`FieldDef` already produce.

---

## 7. Requirements Index

| ID | Requirement |
| :--- | :--- |
| `JDM-NAMING-001` | The developer base class and annotations MUST NOT share a Java simple name; MVP resolves this as `jodoo.core.model.Record<T>` plus `@Model`/`@Inherit` (§P3). |
| `JDM-API-001` | `@Model` classes MUST compile to existing `AddonCode.ModelSpec` contributions and `FieldDef` fields; class state is not persisted. |
| `JDM-API-002` | `@Inherit` classes MUST compile to `AddonCode.ExtensionSpec` plus method layers on the target; they do not own the target model. |
| `JDM-FIELD-001` | `Field<T>` declarations MUST be static immutable descriptors named by their Java identifier; names are validated by `FieldDef`. |
| `JDM-FIELD-002` | Descriptor factories and values MUST follow the §2.3 Java/`FieldType` mapping; descriptors carry no business data and create no Registry entries themselves. |
| `JDM-METHOD-001` | Public instance methods MUST be `RECORD` layers and public static methods `MODEL` layers with injected `Env`; helpers, Object methods and inherited methods are excluded; overloads and CRUD-base public methods are rejected in the MVP. |
| `JDM-METHOD-002` | Java methods MUST be registered through existing `MethodSpec`/`Method`/`Call`/`Model.invoke` dispatch; RPC, controllers and declared `MethodKind` semantics remain unchanged. |
| `JDM-RS-001` | `env.of(Class)` MUST return a `ModelSet` bound to that `Env` (same identity, ACL and pinned generation), accept only `@Model` classes present in the current registry, and reject `@Inherit` classes. |
| `JDM-RS-002` | `browse`/`create`/`search`/`get`/`set`/iteration MUST expose the §3 API, coerce values per §2.3, and honour ACL plus existing CRUD override entry points. |
| `JDM-EXT-001` | `invokeSuper` MUST delegate only to `Call.invokeSuper` and only during layer dispatch; Java `super` and direct calls MUST be documented as non-layer operations. |
| `JDM-EXT-002` | Multi-addon execution order MUST be the existing module topological order followed by per-addon contribution order, with each Java class emitted as an ordered contribution; uninstall withdraws only that addon's layers and owned models. |
| `JDM-META-001` | Discovery MUST be explicit via `AddonCode.modelClasses()` and/or `manifest.toml model_classes`; no classpath scanning; validation failures occur before generation publication. |
| `JDM-META-002` | All contributions MUST enter the existing `ModelDef` → `Registry` generation pipeline; in-flight `Env` pinning, uninstall cleanup and `DeclarativeModelDefCodec` behavior stay unchanged. |
| `JDM-COMPAT-001` | Existing `AddonCode` APIs, `ModelDef` builder, dynamic models, `MetaModelMutations`, `DeclarativeModelDefCodec`, `RegistrySync`, RPC and webclient contracts MUST remain source- and behavior-compatible. |
| `JDM-COMPAT-002` | The implementation MUST use only pure JDK 17 APIs and explicit reflection, add no codegen or third-party dependency, and leave browser WASM/JS assets unaffected. |

---

## 8. Verification Plan (After Approval)

1. Add `features/developer_model_api.feature` with Gherkin scenarios mapping one-to-one to `JDM-*` requirements and add `test/jodoo/core/bdd/DeveloperModelApiBddTest.java` registered in `TestSuite.CLASSES`.
2. Add a test fixture addon under `test/fixtures/addons/model_api_demo/` with a `manifest.toml` `model_classes` list, a `@Model` class, an `@Inherit` class, a second addon extending the same model for multi-addon order, and one deliberately invalid class case for activation rollback.
3. Cover at minimum: annotation-to-IR mapping, field descriptor mapping and invalid names, method kind detection and RPC parity, typed recordset CRUD and iteration, `invokeSuper` through layers and direct-call boundary, generation pinning and uninstall, explicit discovery (no `modelClasses`/manifest entries means no models), and compatibility with existing `AddonCode` / dynamic models.
4. Run `./run-tests.sh` (Java compile, BDD/unit tests, WASM build, JS tests) and require all tests to pass before any commit.
5. After implementation, update the status of this document from Proposed to Written and register the implemented sections in `docs/README.md` and the relevant mechanism documents (`ARCHITECTURE.md`, `ADDON-EXTENSION.md`, `PROJECT-ADDON.md`, `MODULE-LIFECYCLE.md`).

### Open decisions for reviewers

1. Confirm the naming resolution (`Record<T>` base + `@Model`/`@Inherit`, §P3).
2. Confirm that Java model classes reject public CRUD-base methods in the MVP and keep CRUD overrides on `AddonCode.methods()`.
3. Confirm that typed relations, Java computed fields and model-class constraints stay deferred as listed in §6.2.
