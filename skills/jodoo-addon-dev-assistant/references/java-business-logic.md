# Compiled Java Business Logic

## `AddonCode` Contract

`src/jodoo/core/module/AddonCode.java` extends `ModuleHook` and is the single business-logic
entry point for an addon. Each class named in `manifest.toml` `code` must be public, have a
public no-argument constructor, implement `addon()` returning the exact manifest name, and be
stateless (cache singletons are shared; all request context flows through `Call.env` / `Env`).

```java
public final class MyModels implements AddonCode {
    @Override public String addon() { return "my_addon"; }

    @Override public List<ModelSpec> models() { ... }
    @Override public List<MethodSpec> methods() { ... }
    @Override public List<AddonController> controllers() { ... }
    @Override public List<ServerActionSpec> serverActions() { ... }
    @Override public void postInit(Env env) { ... }   // ModuleHook
}
```

`ModuleHook` provides `preInit(Env)`, `postInit(Env)`, and `uninstall(Env)` for data migration,
initialization, and cleanup; every hook receives a bootstrap `Env` pinned to the generation
published at that point.

## Models and Fields

`AddonCode.ModelSpec(name, recName, fields)` declares a whole model using the builder
`FieldDef.of(name, FieldType.CHAR).label("...").required(true).defaultValue(...).build()`.
Common field types include `CHAR`, `TEXT`, `INTEGER`, `FLOAT`, `BOOLEAN`, `DATE`,
`DATETIME`, `SELECTION`, `MANY2ONE`, `ONE2MANY`, `MANY2MANY`, and `BINARY`. Selection fields use
`.selection("todo", "in_progress", "done")`; relation fields use `.comodel(...)` and
`.ondelete("set_null")`. Model names match `[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*` and field
names match `[a-z_][a-z0-9_]*`.

## Method Layers and CRUD Overrides

`AddonCode.MethodSpec(model, name, Method)` binds a `(Call, Object...) -> Object` body to a model.
Layers are appended as the outermost layers of the target model's ordered method chain in
install order, so they can override declarative methods or base CRUD and delegate downward:

```java
new MethodSpec("todo.task", "unlink", (call, args) -> {
    for (int id : Values.idsOf(args.length > 0 ? args[0] : null))
        if (Boolean.TRUE.equals(call.env.read("todo.task", id, "is_starred")))
            throw new IllegalArgumentException("starred task cannot be deleted");
    return call.invokeSuper(args);
});
```

`Call` also exposes an Odoo-style `self` facade for the common recordset patterns:
`call.get(field)` reads one field from the first record, `call.read(fields...)` returns
`id` + requested fields for the whole recordset, `call.write(vals)`, `call.create(vals)`
and `call.unlink()` delegate to `Env` (matching Odoo's `self.write({...})` / `True`
return), `call.vals()` returns a mutable copy of the incoming `create`/`write` values,
and `call.superWith(vals)` delegates to the previous layer with modified `vals`:

```java
new MethodSpec("todo.task", "write", (call, args) -> {
    Map<String, Object> vals = call.vals();
    if (vals.containsKey("name"))
        vals.put("name", String.valueOf(vals.get("name")).trim());
    return call.superWith(vals);
});
```

`Call.invokeSuper(Object... args)` walks to the previous layer; at the bottom,
`CrudMethods.invokeBase` executes `create`, `write`, `unlink`, `read`, `search`,
`search_count`, `search_read`, `read_group`, `name_get`, `name_search`.
`WebClientProtocol` and `RpcServer` dispatch CRUD through the same chain whenever the model
declares the corresponding layer, so an addon override is visible to both JSON-RPC and the
browser webclient. View object buttons (`<button type="object" name="action_done">`) call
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

When `code` is a dotted handler name (such as `todo.archive_done`) matching a
`ServerActionSpec(name, handler)` exported by `AddonCode.serverActions()`, execution dispatches
to that compiled `ServerActionHandler.execute(ServerActionContext)` instead. `state=object` calls
a named model method (`method=...`), `state=formula` evaluates a safe `Expr` (`value=...`), and
`state=multi` runs `child_ids` in `(sequence, id)` order. `ServerActionContext` provides
`env()`, `ids()`, `model()`, `get(field)`, and `context(key)`. Handlers are published in
`Registry.serverActions` only while the addon is installed and always run on the caller's
`Env`.

## Environment, ACL and Boundaries

- `Env` pins one immutable `Registry` generation and a caller `uid`; `env.sudo()` bypasses
  checks while sharing transaction state.
- Three-layer ACL (`AclService`): global/group rights from `ir.model.access`, field-level
  `FieldDef.groups` / `ir.model.fields.groups`, record-level `ir.rule` `domain_force`. Addon
  methods and controllers must operate through `Env` and never bypass it with raw store access.
- `security/ir.model.access.csv` uses the Odoo 17/18/19 four-column `perm_*` contract
  (`group_id/id` may be empty for a global rule). CSV is read with UTF-8 BOM stripped.
- `security/*.xml` record rules and `i18n/*.pot` catalogs are parsed/discovered for structural
  compatibility; they are not implicitly loaded into ACL or translation tables.
- `ir.actions.server` executes authored code blocks (`ServerActionCode`), compiled Java
  `ServerActionSpec` handlers, model method layers, safe `Expr` formulas or child action
  chains via `/web/action/run`, JSON-RPC `ir.actions.server.run`, or
  `ServerActionService.execute`. Never introduce a Python or third-party script engine.
