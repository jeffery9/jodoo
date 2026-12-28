# Compiled Java Business Logic

## JDM Model Classes and `AddonCode` Contract

`src/jodoo/core/module/AddonCode.java` extends `ModuleHook` and remains the single business-logic
entry point for an addon. Each class named in `manifest.toml` `code` must be public, have a
public no-argument constructor, implement `addon()` returning the exact manifest name, and be
stateless (all request state flows through `Env` and bound recordsets). Models, fields and
business methods are declared as JDM model classes extending `jodoo.core.orm.Record<T>` and
returned explicitly from `modelClasses()` (or listed under `manifest.toml` `model_classes`):

```java
public final class MyModels implements AddonCode {
    @Override public String addon() { return "my_addon"; }

    @Override public List<Class<? extends Record<?>>> modelClasses() {
        return List.of(SaleOrder.class, SaleOrderExt.class);
    }
    @Override public List<AddonController> controllers() { ... }
    @Override public List<ServerActionSpec> serverActions() { ... }
    @Override public void postInit(Env env) { ... }   // ModuleHook
}
```

`ModuleHook` provides `preInit(Env)`, `postInit(Env)`, and `uninstall(Env)` for data migration,
initialization, and cleanup; every hook receives a bootstrap `Env` pinned to the generation
published at that point. Controllers, server actions, hooks and AI contributions stay on
`AddonCode`. The legacy `models()` / `extensions()` / `methods()` records remain supported for
existing addons, but new code declares model classes; see `docs/DEVELOPER-MODEL-API.md`.

## Models and Fields

A model class extends `Record<T>`, declares static `_name` / `_inherit` / `_inherits` and flags
(`_rec_name`, `_abstract`, `_transient`, `_immutable`, `_order`, `_description`, `_sql_constraints`,
...), and declares immutable `Field<T>` descriptors through `jodoo.core.model.fields`:

```java
public class SaleOrder extends Record<SaleOrder> {
    public static final String _name = "sale.order";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().required().label("Order Name");
    public static final Field<String> state =
            fields.Selection("draft", "confirmed").defaultValue("draft")
                    .selectionLabel("draft", "Draft");
    public static final Field<Double> amount = fields.Float().digits(2);
    public static final Field<Integer> partner_id = fields.Many2one(ResPartner.class);
    public static final Field<List<Integer>> line_ids =
            fields.One2many(SaleOrderLine.class, "order_id");
}
```

Field factories map to existing ORM types: `Char`, `Text`, `Html`, `Integer`, `Float`,
`Monetary`, `Boolean`, `Date`, `DateTime`, `Selection`, `Many2one`, `One2many`, `Many2many`,
`Binary`, `Image`, `Json`, `Geometry`, `Reference`, `Priority`, and `Properties`. Descriptor
modifiers are chainable and return a new immutable `Field<T>` with no `.build()` step:
`required()`, `readonly()`, `label(...)`, `defaultValue(...)`, `selectionLabel(...)`,
`computeMethod(method, dependsOn...)`, `related(path)`, `ondelete(OnDelete.CASCADE)`,
`groups(...)`, `help(...)`, `index()`, `domain(...)`, `context(...)`, etc. The Java static field
identifier is the ORM field name; model names match `[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*` and
field names match `[a-z_][a-z0-9_]*`. Relation descriptors carry their comodel class and support
typed `getMany2one(field)` / `related(field)` / `setMany2one` / `setRelated` accessors.

A foreign model is extended in place by a class declaring static `_inherit` without its own
`_name`; fields, `_inherits` and constraints declared there are additive, and the extension
class is returned from `modelClasses()` alongside the base model:

```java
public class SaleOrderExt extends Record<SaleOrderExt> {
    public static final String _inherit = "sale.order";
    public static final Field<String> note = fields.Char();

    public String action_confirm() throws Exception {
        Object result = invokeSuper();
        set(note, "confirmed");
        return String.valueOf(result);
    }
}
```

## Method Layers and CRUD Overrides

Public instance methods declared on a model class become `RECORD` layers; public static methods
whose first parameter is `Env` become `MODEL` layers (the `Env` is injected, not an RPC
argument); private/protected/package helpers are never layers. Business state is read and written
through `get(Field)` / `set(Field, value)`, `write(...)`, `read(...)`, `unlink()` and typed
`env.of(Model.class)` `ModelSet` helpers, so ACL, field groups, record rules and generation
pinning always apply:

```java
public boolean action_confirm() throws Exception {
    set(state, "confirmed");
    return true;
}

public static int count_orders(Env env) {
    return env.of(SaleOrder.class).searchCount(List.of());
}
```

Layers are appended as the outermost layers of the target model's ordered method chain in
install order; an extension class overrides a method by declaring it and delegating downward
with `invokeSuper(...)` (or `invokeSuper(ids, vals)` for CRUD overrides). `@Constraint({...})` on
a public instance method registers an `Env.flush` constraint, `fields.*.computeMethod(...)`
(plus optional `@depends`) binds compute methods, and `@Onchange({"field"})` binds typed
onchange methods.

Canonical CRUD overrides (`create`, `write`, `unlink`, `read`, `search`, `search_count`,
`search_read`, `read_group`, `name_get`, `name_search`, plus parity helpers) keep the canonical
positional arguments and delegate to the base ORM layer through `invokeSuper(...)`:

```java
public int create(Map<String, Object> vals) throws Exception {
    Map<String, Object> next = new LinkedHashMap<>(vals);
    if (next.containsKey("name"))
        next.put("name", String.valueOf(next.get("name")).trim());
    Object id = invokeSuper(next);
    if (!(id instanceof Number n))
        throw new IllegalStateException("base create did not return an id");
    return n.intValue();
}

public boolean unlink(List<Integer> ids) throws Exception {
    for (SaleOrder order : env().of(SaleOrder.class).browse(ids))
        if ("confirmed".equals(order.get(state)))
            throw new IllegalArgumentException("confirmed order cannot be deleted");
    return Boolean.TRUE.equals(invokeSuper(ids));
}
```

`Record.call(method, args...)` and `env.invoke(model, ids, method, args)` dispatch through the
full layer chain, so addon overrides, JSON-RPC and the browser webclient see the same chain.
View object buttons (`<button type="object" name="action_done">`) call
`env.invoke(model, ids, method, args)` through `/web/dataset/call_kw`.

## Controllers

`AddonController.code(addon, route, methods, auth, responseType, contentType, handler)` declares
an HTTP route analogous to Odoo `@http.route`. Routes support `<int:name>` and `{name}` path
templates; `auth` is `none`, `public`, or `user`; `responseType` is `json` or `http`.
The handler receives `(Env env, AddonController.Request req)` with `req.path()`, `req.query()`,
and `req.body()`. Keep handlers thin: extract parameters, then delegate business actions to
`env.invoke(model, ids, method, args)` so ACL and generation pinning apply.

`AddonRouter` (`src/jodoo/core/module/AddonRouter.java`) dispatches only routes owned by
installed modules; `RpcServer` and `JodooServer` register the `/` context for addon routes.
`window.jodoo.controller` in the browser calls these endpoints directly.

## Server Action Code Blocks and Handlers

`ir.actions.server` with `state=code` primarily runs an **authored code block** written directly
in the `code` field. `ServerActionCode` interprets Python-shaped indentation, `if`/`elif`/`else`,
`for`, `return`, assignments, lists/dicts, and calls on `env`, `model`, `records`, and `record`
against the caller's `Env` (no Python interpreter, compilation, or dynamic class generation):

```python
for task in records:
    if task.state == 'done' and task.active:
        task.write({'active': False})
return len(records)
```

When `code` is a dotted handler name (such as `project.archive_done`) matching a
`ServerActionSpec(name, handler)` exported by `AddonCode.serverActions()`, execution dispatches
to that compiled `ServerActionHandler.execute(ServerActionContext)` instead. `state=object` calls
a named model method (`method=...`), `state=formula` evaluates a safe `Expr` (`value=...`), and
`state=multi` runs `child_ids` in `(sequence, id)` order. `ServerActionContext` provides
`env()`, `ids()`, `model()`, `get(field)`, and `context(key)`. Handlers are published in
`Registry.serverActions` only while the addon is installed and always run on the caller's
`Env`.

## AI Contributions and Agent Skills

An addon extends the built-in agent runtime through generation-scoped overrides on
`AddonCode`; each list is empty by default and is published atomically with the addon's
`Registry` generation and withdrawn on uninstall/rollback:

- `aiTools()` — `AiToolSpec(name, description, inputSchema, allowedArgs, handler)`; handlers
  receive the caller's `Env` and must validate hostile input themselves.
- `aiProviders()` — `AiProviderSpec(name, factory)` where the factory returns a `ModelProvider`.
- `aiRoles()` — `AiAgentSpec` internal agent role declarations with allowlisted tools and routing.
- `aiSkills()` — `AiSkillSpec(name, description, instructions, allowedTools[, providerName])`;
  name matches `^[a-z][a-z0-9_.-]{0,39}$`, description is required (max 256 chars),
  instructions are required (max 8,192 chars), `allowedTools` is a non-empty unique list of
  tool names, and `providerName` optionally names one of the generation's providers.

```java
@Override
public List<AiSkillSpec> aiSkills() {
    return List.of(new AiSkillSpec("partner_review",
            "Review accessible partners with a read-only count and summary",
            "Use partner_count to count accessible partner records. Do not modify data.",
            List.of("partner_count", "search_read"), "scripted"));
}
```

At runtime `AgentSkillService` validates the skill and every declared tool against the current
generation, resolves the named provider (or the default provider) behind
`Neutralization.assertEgressAllowed` and `ai.enabled`, composes `Skill <name>: <description>`
plus instructions into `ai.agent.session.system_prompt` (audited with `system_prompt_hash` and
`skill` on both `ai.agent.session` and `ai.agent.run`), and runs the loop with
`new ToolRegistry(reg, allowedTools)`. Tools still execute on the caller's `Env`, so ACL errors
surface as tool error steps and restricted callers cannot escalate; unknown skills, missing
tools/providers and a disabled runtime fail with `IllegalArgumentException` before any provider
call or audit row. `ai_agent_skill_list` omits instructions, `ai_agent_skill_describe` includes
them, and `ai_agent_skill_run` starts the skill. Addon-owned skill behavior belongs in the
addon's own `tests/features/` and `tests/java/` (see `addons/ai/`).

## Environment, ACL and Boundaries

- `Env` pins one immutable `Registry` generation and a caller `uid`; `env.sudo()` bypasses
  checks while sharing transaction state.
- Three-layer ACL (`AclService`): global/group rights from `ir.model.access`, field-level
  `groups(...)` (`Field<T>.groups(...)` / `ir.model.fields.groups`), record-level `ir.rule`
  `domain_force`. Addon methods and controllers must operate through `Env` and never bypass it
  with raw store access.
- `security/ir.model.access.csv` uses the Odoo 17/18/19 four-column `perm_*` contract
  (`group_id/id` may be empty for a global rule). CSV is read with UTF-8 BOM stripped.
- `security/*.xml` record rules and `i18n/*.pot` catalogs are parsed/discovered for structural
  compatibility; they are not implicitly loaded into ACL or translation tables.
- `ir.actions.server` executes authored code blocks (`ServerActionCode`), compiled Java
  `ServerActionSpec` handlers, model method layers, safe `Expr` formulas or child action
  chains via `/web/action/run`, JSON-RPC `ir.actions.server.run`, or
  `ServerActionService.execute`. Never introduce a Python or third-party script engine.
