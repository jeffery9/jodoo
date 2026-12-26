---
name: jodoo-addon-dev-assistant
description: This skill should be used when developing, extending, or reviewing Odoo-style addons for the pure-JDK jodoo runtime, including manifest.toml declarations, compiled Java AddonCode models/methods/controllers, _inherit-style incremental model extensions, declared MODEL/RECORD method kinds, module lifecycle and on-demand enablement, three-layer ACL, addon XML/CSV/static assets, webclient SDK and Odoo-style define/patch, and TDD verification. Use for requests such as "create a jodoo addon", "add a Java model method or controller route", "override CRUD in an addon", "extend a model owned by another addon", "declare a model-level or record-level method", "enable or uninstall an addon on demand", "implement an Odoo-style patch in the webclient", "撰写 jodoo addon", "在 addon 重载 crud", "在 addon 增量扩展模型", "声明 model 方法或 record 方法", or "实现 odoo define patch".
agent_created: true
---

# jodoo Addon Development Assistant

## Activation Signals

Activate this skill for any work on `jodoo/addons/*` or the addon/webclient contracts in
`jodoo/src/jodoo/core/module/` and `jodoo/src/jodoo/core/web/`:

- Creating or restructuring an Odoo-style addon under `addons/<name>/` with `manifest.toml`.
- Defining models, typed fields, CRUD overrides, view button actions, or business methods in compiled Java.
- Extending a model owned by the core or another addon (`_inherit`-style delta) or declaring a
  method's dispatch kind (`MODEL` / `RECORD`).
- Declaring HTTP controller routes in Java and calling them from browser components.
- Enabling, disabling, upgrading, or debugging on-demand module activation and persisted state.
- Authoring views, menus, actions, XML data, ACL CSV, record rules, demo data, i18n, or browser assets.
- Extending `addons/web` (semantic SDK, `odoo.define` / `odoo.patch`) or troubleshooting backend web routes.

This skill is a **capability activator**, not a knowledge base. Load only the reference files
needed for the current branch; treat the source tree and `AGENTS.md` as authoritative.

## Non-Negotiable Gates

1. **Pure JDK 17, zero dependencies**: no Python in `src/`, `addons/`, or `host/`; no third-party
   libraries; no runtime source compilation, bytecode generation, or dynamic class loading beyond
   `Class.forName` on classes already compiled into the classpath by `run-tests.sh`, `run-server.sh`,
   or `docker/Dockerfile`. Keep `manifest.toml` as the manifest format; never introduce `.py`.
2. **Compiled Java is the business-logic path**: put models, fields, method layers, controller
   routes, and lifecycle hooks in `AddonCode` classes listed in `manifest.toml`'s `code` key.
   Declare a whole new model with `models()`; extend a model owned by the core or another addon
   with `extensions()` returning `ExtensionSpec(inherit, recName, fields, constraints)` — additive
   fields, `rec_name` and constraints only, never a redeclaration of the target. An extension
   target is not an owned model, so uninstall withdraws the delta while the foreign model's
   records survive. Declarative `models/*.json` (`ModuleSpec` / `AddonMethod`) and
   `controllers/*.json` are a frozen compatibility path and must not be extended. XML/CSV files
   carry metadata and initialization data only; `security/` and `i18n/` are parsed and validated,
   never implicitly written into ACL or rules.
3. **On-demand activation**: every addon is compiled into the classpath but loaded only when
   enabled. Use `auto_install = false` for opt-in addons; `ModuleManifest.codeClasses` keeps class
   names inert until `ModuleManager` resolves them on install/upgrade/uninstall. Persisted
   `ir.module.module` state survives restart; an explicitly uninstalled `auto_install` addon is
   not silently re-enabled.
4. **Ordered layers and generation pinning**: business methods receive `Call` and delegate to the
   previous layer via `call.invokeSuper(args)`; the base ORM layer is `CrudMethods.invokeBase`.
   Controllers and hooks receive `Env` pinned to one immutable `Registry` generation, with
   three-layer ACL (model, field, record) enforced. Never bypass `Env` for addon logic.
5. **Declared method kinds**: `MethodSpec(model, name, body, MethodKind)` states how a layer is
   dispatched. `MODEL` runs once with an empty recordset and must not read `self` fields
   (`call.get` / `call.read` throw); `RECORD` requires a non-empty recordset; `UNDECLARED` (the
   three-argument constructor) keeps the permissive legacy dispatch of existing addons and CRUD
   overrides. A declared kind on a base CRUD name is rejected because `CrudMethods` owns that
   dispatch. `call.kind()` and `call.invokeSuper(args)` preserve the kind down the chain, and
   `RpcServer`, `WebClientProtocol` and `AddonRouter` all honor it: a `MODEL` method consumes no id
   list (`args: []` is valid), a `RECORD` method keeps `args[0] = ids` / the route's `"ids"`. Only
   the outermost layer's kind governs dispatch; ACL, field groups and record rules are unchanged.
6. **Web split**: `addons/web/` is the Odoo-style addon (manifest, launcher XML, shell and SDK);
   `src/jodoo/core/web/` is the backend web layer (`WebBackend`, `WebApp`, `WebClientProtocol`).
   `WebApp` is the unified `/web/*` entry point and returns 404 when `web` is uninstalled.
   Browser extensions use `odoo.define` / `odoo.patch` with `this._super`; keep the strict CSP
   free of external URLs, `eval(`, and `new Function`.
7. **Full TDD and honest evidence**: add one Gherkin scenario per behavior in `features/*.feature`
   and a 1:1 `@Test` in `test/jodoo/core/bdd/*BddTest.java`; write production code only after the
   scenario fails. Run `./run-tests.sh` and record actual results. Never claim an unrun test,
   unperformed HTTP request, or unexecuted browser interaction as passed.
8. **Engineering conventions**: English documentation, English Conventional Commits with a
   capitalized subject, no numeric numbering in docs, Gherkin as specification only, no 300-line
   class cap, and synchronized counts in `README.md` / `AGENTS.md` whenever tests or classes change.

## Reference Routing

| Trigger | Read |
| :--- | :--- |
| Starting any addon task | `references/addon-layout.md` |
| Writing Java models, methods, CRUD overrides, hooks, controllers, ACL | `references/java-business-logic.md` |
| Extending a foreign model with `extensions()`, or declaring `MODEL` / `RECORD` kinds | `docs/ADDON-EXTENSION.md` and `addons/extension_demo/` |
| Working on `addons/web`, SDK modules, `define`/`patch`, or backend web routes | `references/webclient-and-sdk.md` |
| Writing scenarios, running gates, updating docs, committing | `references/tdd-and-gates.md` |

Load one or two references at a time; return to the task after reading.

## Workflow

```text
Classify placement → Write Gherkin + BDD (red) → Implement addon core (green)
→ Add assets/docs → Run full gate and static checks → Commit in logical units
```

1. **Classify placement**: decide whether the change belongs to a new/existing addon in
   `addons/<name>/`, `addons/web/`, or `src/jodoo/core/`. Prefer the addon layer over core
   modification; avoid introducing a second declaration source for the same model. Decide
   ownership first: a model the addon owns is declared with `models()`, a model owned by the core
   or another addon is extended in place with `extensions()`.
2. **Write the failing scenario**: add a scenario to the matching `features/*.feature` and the
   1:1 `@Test` to its `*BddTest.java`, asserting observable behavior (routes, registry models,
   XML/JS content, lifecycle state) rather than implementation trivia. Run `./run-tests.sh` and
   confirm that only the new scenario fails.
3. **Implement the addon**:
   - Create `manifest.toml` with `name`, `version`, `depends`, `data`, `code`, and `auto_install`
     set intentionally (`false` for opt-in).
   - Implement `AddonCode` under `models/`, `controllers/`, and `actions/`; declare `models()` for
     models the addon owns, `extensions()` for additive deltas on a foreign model, `methods()`
     with an explicit `MethodKind` whenever the dispatch contract matters, `controllers()`,
     `serverActions()`, and optional `ModuleHook` callbacks; delegate overrides with
     `call.invokeSuper(args)` and forward controller actions through `env.invoke(...)`.
   - Add views/actions/menus in `views/*.xml`, initialization data in `data/*.xml`, demo data in
     `data/*_demo.xml`, ACL in `security/ir.model.access.csv` (no UTF-8 BOM), and browser assets
     under `static/`.
   - Copy new addon Java and resources into `out/` using the existing build scripts so classpath
     discovery and `Class.forName` work identically in tests and at runtime.
4. **Extend the webclient** (when needed): register core modules with `sdk.define`, use
   `odoo.define` for addon modules and `odoo.patch` for field widgets or view renderers with
   `this._super(...args)`, and declare scripts in the `manifest.toml` `[assets]` table.
5. **Verify**: run `./run-tests.sh` (full gate), `bash -n` on shell scripts, `node --check` on every
   JS asset, XML well-formedness, and a host smoke test for route/enablement changes. Update
   `README.md`, `AGENTS.md`, and `docs/*` counts and behavior descriptions.
6. **Commit in logical units**: group interdependent core/web classes, each addon package,
   feature specs plus tests, and documentation into separate English Conventional Commits;
   verify each commit's compile/gate boundary before moving on.

## Scripts

```bash
bash skills/jodoo-addon-dev-assistant/scripts/verify_addon.sh addons/<name>
bash skills/jodoo-addon-dev-assistant/scripts/scaffold_addon.sh <name> --author "<author>"
```

`verify_addon.sh` performs deterministic static checks on an addon directory and is **not** a
substitute for `./run-tests.sh`. `scaffold_addon.sh` writes a minimal Odoo-layout skeleton to a
target directory and refuses to overwrite an existing addon.

## Definition of Done

- [ ] Addon follows the Odoo physical layout with `manifest.toml` and no `.py` files.
- [ ] Business logic lives in compiled Java `AddonCode`; no new declarative JSON business steps.
- [ ] `manifest.toml` `code` names match public no-arg Java classes whose `addon()` equals the
      manifest name; `auto_install` is explicitly chosen and opt-in addons are inactive until enabled.
- [ ] CRUD overrides delegate with `call.invokeSuper(args)`; controllers and hooks use `Env`.
- [ ] Extension deltas are additive, target a model the addon does not own, and are withdrawn on
      uninstall while the target model's records survive.
- [ ] Declared `MODEL` / `RECORD` kinds match the dispatcher contract (empty versus non-empty
      recordset, no `self` field reads on `MODEL`) across every entry point the addon exposes.
- [ ] ACL CSV, XML, and JS assets parse cleanly; browser assets stay CSP-safe and self-contained.
- [ ] 1:1 Gherkin scenario and BDD `@Test` added; `./run-tests.sh` passes with zero failures.
- [ ] Documentation and counts synchronized; static checks and any claimed runtime smoke test
      were actually executed; work committed in logical English Conventional Commits.
