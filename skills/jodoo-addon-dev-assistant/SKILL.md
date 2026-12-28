---
name: jodoo-addon-dev-assistant
description: This skill should be used when developing, extending, or reviewing Odoo-style addons for the pure-JDK jodoo runtime, including manifest.toml declarations, addon-owned BDD features and Java/JS tests declared under [tests], compiled Java AddonCode models/methods/controllers, _inherit-style incremental model extensions, declared MODEL/RECORD method kinds, module lifecycle and on-demand enablement, three-layer ACL, addon XML/CSV/static assets, webclient SDK and Odoo-style define/patch, TDD verification, and encouraged formal invariant proof practice. Use for requests such as "create a jodoo addon", "add a Java model method or controller route", "add addon BDD feature or tests", "declare [tests] in addon manifest", "prove an addon invariant", "override CRUD in an addon", "extend a model owned by another addon", "declare a model-level or record-level method", "enable or uninstall an addon on demand", "implement an Odoo-style patch in the webclient", "撰写 jodoo addon", "在 addon 重载 crud", "在 addon 增量扩展模型", "声明 model 方法或 record 方法", or "实现 odoo define patch".
agent_created: true
---

# jodoo Addon Development Assistant

## Activation Signals

Activate this skill for any work on `jodoo/addons/*` or the addon/webclient contracts in
`jodoo/src/jodoo/core/module/` and `jodoo/src/jodoo/core/web/`:

- Creating or restructuring an Odoo-style addon under `addons/<name>/` with `manifest.toml`.
- Defining models, typed fields, CRUD overrides, view button actions, or business methods in compiled Java.
- Adding, moving, or reviewing addon-owned BDD features, Java tests, JS tests, or `manifest.toml`
  `[tests]` declarations.
- Reasoning about or proving safety-critical addon invariants (ACL, lifecycle, state machines,
  idempotency, concurrency).
- Extending a model owned by the core or another addon (`_inherit`-style delta) or declaring a
  method's dispatch kind (`MODEL` / `RECORD`).
- Declaring HTTP controller routes in Java and calling them from browser components.
- Contributing generation-scoped addon AI tools, model providers, agent roles or agent skills (`aiTools()` / `aiProviders()` / `aiRoles()` / `aiSkills()`), or reviewing skill allowlists, prompts and audit fields.
- Enabling, disabling, upgrading, or debugging on-demand module activation and persisted state.
- Authoring views, menus, actions, XML data, ACL CSV, record rules, demo data, i18n, or browser assets.
- Extending `addons/web` (semantic SDK, `odoo.define` / `odoo.patch`) or troubleshooting backend web routes.

This skill is a **capability activator**, not a knowledge base. Load only the reference files
needed for the current branch; treat the source tree and `AGENTS.md` as authoritative.

## Addon Responsibilities and Owned Resources

Every addon under `addons/<name>/` is a **self-contained package**: it owns its declarations,
business logic, presentation/data assets, and the specifications and tests for its own behavior.

| Path inside `addons/<name>/` | Responsibility |
| :--- | :--- |
| `manifest.toml` | Package contract: `name`, `version`, `depends`, `code`, `data`, `demo`, `[assets]`, and `[tests]` (`java`, `js`, `features`) |
| `models/`, `controllers/`, `actions/` | Compiled Java JDM model classes (`Record<T>`), `AddonCode` entry classes returning `modelClasses()`, hooks, controllers, server actions and generation-scoped AI contributions (`aiTools()`, `aiProviders()`, `aiRoles()`, `aiSkills()`) |
| `views/`, `data/`, `security/`, `i18n/` | Views/actions/menus, initialization and demo XML, ACL CSV, translation catalog |
| `static/`, `icons/` | Browser assets and application icon; never test files |
| `tests/features/*.feature` | Addon-owned pure Gherkin BDD specifications, declared in `[tests] features` |
| `tests/java/**/*.java` | Addon-owned Java unit/BDD tests, declared in `[tests] java` |
| `tests/js/*.test.js` | Addon-owned JavaScript tests, declared in `[tests] js` |
| `README.rst`, `DESCRIPTION.rst` | Addon package documentation |

Ownership rules:

1. **Tests travel with the addon**: an addon-specific scenario belongs under
   `addons/<name>/tests/features/*.feature`, and its corresponding test belongs under
   `addons/<name>/tests/java/` (or `tests/js/`). Core-only platform behavior stays in root
   `features/*.feature` and `test/jodoo/core/bdd/`. Never place addon-specific features or tests
   in the core `features/` or `test/` trees, and never register addon test classes in
   `TestSuite.CLASSES`.
2. **Declare every addon test resource in `manifest.toml`**:
   ```toml
   [tests]
   java = ["tests/java/jodoo/addons/<name>/FeatureBddTest.java"]
   js = ["tests/js/<name>.test.js"]
   features = ["tests/features/<name>.feature"]
   ```
   `AddonPackage.tests(addon)` is the single source of truth. Paths are addon-relative with
   required prefixes/suffixes (`tests/java/` + `.java`, `tests/js/` + `.test.js`,
   `tests/features/` + `.feature`). Absolute paths, `..`, backslashes, `//`, unknown keys or
   extensions, and symlink escapes are rejected fail-closed without changing registry generation.
3. **1:1 BDD mapping**: each `Scenario` (or `Examples` row) in an addon feature maps to exactly
   one `@Test("Given ...; when ...; then ...")` method in the addon's Java test class. Addon Java
   test classes live in the addon's Java package (for example `jodoo.addons.<name>`), and the
   feature path lives in the addon's `tests/features/`. `BddSupport` is public and may be imported
   from core for shared runtime builders and record helpers.
4. **Automatic discovery**: `host/AddonTests.java` lists declared paths for `java`, `js`, and
   `features`; `TestRunner.discover` compiles declared addon Java into `out-test` and loads it by
   `Class.forName`; `run-js-tests.sh` appends declared JS test files to `node --test`;
   `run-tests.sh` runs the combined suite. No hard-coded addon test list exists.
5. **Tests are package data, not web assets**: keep all test files under `tests/`. `run-tests.sh`
   never copies `*/tests` into `out/addons`, and `WebApp` serves only `static/` and `icons/icon.png`,
   so tests are never exposed over `/web/addons/<name>/...`. Never place features/tests under
   `static/`.
6. **Extension deltas follow the owning addon**: when an addon extends a foreign model with a
   model class declaring static `_inherit`, that addon owns the feature and tests describing the
   delta. Do not add them to the target model's addon or the core test tree.

## Formal Proof Practice (Encouraged)

Practicing formal reasoning and proof is **encouraged** for safety-critical addon behavior — ACL
and record-rule boundaries, workflow state machines, lifecycle/uninstall withdrawal, idempotency,
atomic generation publishing, persistence invariants, and concurrency/lease protocols. It
complements Gherkin and Java tests; it never replaces them.

1. **State invariants precisely**: name each invariant, define its scope (entities, state
   variables), assumptions, and one-sentence formal proposition (for example "only an authorized
   active assignment grants unit access"). Keep the statement independent of implementation
   trivia so it can be checked against both model and code.
2. **Build a small proof when it pays off**: follow the existing repository precedent in
   `artifacts/invariants.yaml`, `artifacts/lakefile.lean`, `artifacts/lean-*.lean`, and
   `artifacts/lean-*.md` (pure model, pinned toolchain). Prefer a minimal pure model over
   re-implementing production Java. For addon work, place new proof artifacts alongside the
   existing `artifacts/` convention and keep them out of the runtime classpath.
3. **Be honest about the boundary**: state assumptions explicitly, list out-of-scope properties
   (for example liveness, interleavings, or production conformance) as unverified, and do not
   claim a model proof proves the Java implementation. Proven theorems still require matching
   BDD scenarios and Java tests on the production path.
4. **No fake proofs**: never use `sorry`, `admit`, `unsafe`, or custom axioms to make a proof
   close; audit `#print axioms` and report the actual build command and exit status. If the proof
   toolchain is unavailable or a check was not run, mark it unverified instead of claiming it.
5. **Zero runtime dependency impact**: proof tooling stays in isolated verification artifacts and
   never adds a Java/JS dependency, Python source, or build-time requirement to the addon runtime.
   If a formal model exposes an ambiguity or counterexample, fix the invariant/specification or
   implementation before proceeding.

## Non-Negotiable Gates

1. **Pure JDK 17, zero dependencies**: no Python in `src/`, `addons/`, or `host/`; no third-party
   libraries; no runtime source compilation, bytecode generation, or dynamic class loading beyond
   `Class.forName` on classes already compiled into the classpath by `run-tests.sh`, `run-server.sh`,
   or `docker/Dockerfile`. Keep `manifest.toml` as the manifest format; never introduce `.py`.
2. **Compiled Java is the business-logic path**: declare models, fields and business methods as
   JDM model classes extending `jodoo.core.orm.Record<T>` (static `_name` / `_inherit`,
   `jodoo.core.model.fields` descriptors, public instance `RECORD` methods, public static `Env`
   `MODEL` methods, `@Constraint`, compute methods) and list them explicitly from
   `AddonCode.modelClasses()` or `manifest.toml` `model_classes`. Declare a whole new model with a
   class declaring static `_name`; extend a model owned by the core or another addon with a class
   declaring static `_inherit` — additive fields, `_inherits` and constraints only, never a
   redeclaration of the target. An extension target is not an owned model, so uninstall withdraws
   the delta while the foreign model's records survive. Addon controller routes, server actions,
   lifecycle hooks and AI contributions stay on the `AddonCode` entry class listed in `code`.
   Legacy `models()` / `extensions()` / `methods()` records remain supported for existing addons
   but new code uses model classes. Declarative `models/*.json` (`ModuleSpec` / `AddonMethod`)
   and `controllers/*.json` are a frozen compatibility path and must not be extended. XML/CSV
   files carry metadata and initialization data only; `security/` and `i18n/` are parsed and
   validated, never implicitly written into ACL or rules. Addon AI contributions belong in
   `AddonCode` (`aiTools()`, `aiProviders()`, `aiRoles()`, `aiSkills()`) and are published and
   withdrawn with the `Registry` generation; an agent skill carries bounded static instructions,
   a non-empty tool allowlist and an optional named provider and must declare every tool it
   needs in that allowlist without bypassing `ToolRegistry`, ACL or neutralization.
3. **On-demand activation**: every addon is compiled into the classpath but loaded only when
   enabled. Use `auto_install = false` for opt-in addons; `ModuleManifest.codeClasses` keeps class
   names inert until `ModuleManager` resolves them on install/upgrade/uninstall. Persisted
   `ir.module.module` state survives restart; an explicitly uninstalled `auto_install` addon is
   not silently re-enabled.
4. **Ordered layers and generation pinning**: business methods on JDM model classes delegate to
   the previous layer via `invokeSuper(...)` (or `invokeSuper(ids, vals)` for CRUD overrides);
   the base ORM layer is `CrudMethods.invokeBase` and records read/write through `Env`. Controllers
   and hooks receive `Env` pinned to one immutable `Registry` generation, with three-layer ACL
   (model, field, record) enforced. Never bypass `Env` for addon logic.
5. **Declared method kinds**: public instance methods on `Record<T>` model classes are `RECORD`
   layers (non-empty recordset); public static methods whose first parameter is `Env` are `MODEL`
   layers (empty recordset, `Env` injected, no `self` field reads); canonical CRUD names compile
   as CRUD override layers. Legacy `AddonCode.MethodSpec(model, name, body, MethodKind)` keeps the
   same dispatch semantics for existing addons. `RpcServer`, `WebClientProtocol` and `AddonRouter`
   honor the kind: a `MODEL` method consumes no id list (`args: []` is valid), a `RECORD` method
   keeps `args[0] = ids` / the route's `"ids"`. Only the outermost layer's kind governs dispatch;
   ACL, field groups and record rules are unchanged.
6. **Web split**: `addons/web/` is the Odoo-style addon (manifest, launcher XML, shell and SDK);
   `src/jodoo/core/web/` is the backend web layer (`WebBackend`, `WebApp`, `WebClientProtocol`).
   `WebApp` is the unified `/web/*` entry point and returns 404 when `web` is uninstalled.
   Browser extensions use `odoo.define` / `odoo.patch` with `this._super`; keep the strict CSP
   free of external URLs, `eval(`, and `new Function`.
7. **Full TDD and honest evidence**: add one Gherkin scenario per behavior in the owning addon's
   `addons/<name>/tests/features/*.feature` and a 1:1 `@Test` in its
   `addons/<name>/tests/java/**/*.java`, both declared in `[tests]`; core platform behavior uses
   root `features/*.feature` and `test/jodoo/core/bdd/*BddTest.java`. Write production code only
   after the scenario fails. Run `./run-tests.sh` and record actual results. Never claim an unrun
   test, unperformed HTTP request, or unexecuted browser interaction as passed.
8. **Engineering conventions**: English documentation, English Conventional Commits with a
   capitalized subject, no numeric numbering in docs, Gherkin as specification only, no 300-line
   class cap, and synchronized counts in `README.md` / `AGENTS.md` whenever tests or classes change.

## Reference Routing

| Trigger | Read |
| :--- | :--- |
| Starting any addon task | `references/addon-layout.md` |
| Adding/moving addon BDD features, Java/JS tests, or `[tests]` declarations | `references/addon-layout.md` and `references/tdd-and-gates.md` |
| Hardening safety-critical addon invariants with formal reasoning/proof | "Formal Proof Practice (Encouraged)" above and `artifacts/invariants.yaml`, `artifacts/lean-*.md` |
| Writing JDM model classes, fields, methods, CRUD overrides, hooks, controllers, ACL | `references/java-business-logic.md` and `docs/DEVELOPER-MODEL-API.md` |
| Extending a foreign model with `_inherit`, or declaring `MODEL` / `RECORD` methods | `docs/DEVELOPER-MODEL-API.md`, `docs/ADDON-EXTENSION.md` and `test/fixtures/addons/model_api_*` |
| Working on `addons/web`, SDK modules, `define`/`patch`, or backend web routes | `references/webclient-and-sdk.md` |
| Writing scenarios, running gates, updating docs, committing | `references/tdd-and-gates.md` |

Load one or two references at a time; return to the task after reading.

## Workflow

```text
Classify placement → Write addon Gherkin + BDD (red) → Implement addon core (green)
→ Add assets/docs → Run full gate and static checks → Commit in logical units
```

1. **Classify placement**: decide whether the change belongs to a new/existing addon in
   `addons/<name>/`, `addons/web/`, or `src/jodoo/core/`. Prefer the addon layer over core
   modification; avoid introducing a second declaration source for the same model. Decide
   ownership first: a model the addon owns is declared by a JDM model class with static `_name`,
   a model owned by the core or another addon is extended in place by a model class with static
   `_inherit`; both are listed from `AddonCode.modelClasses()` or `manifest.toml`
   `model_classes`. Decide which addon owns the behavior's feature and tests; they follow the
   owning addon. Identify any safety-critical invariant and, when useful, sketch or check a small
   formal proof alongside the scenario.
2. **Write the failing scenario**: add a scenario to the owning addon's
   `addons/<name>/tests/features/<slug>.feature` and the 1:1 `@Test` to
   `addons/<name>/tests/java/jodoo/addons/<name>/<Name>BddTest.java`, asserting observable behavior
   (routes, registry models, XML/JS content, lifecycle state) rather than implementation trivia.
   Declare both paths in `manifest.toml` `[tests]`. Run `./run-tests.sh` and confirm that only the
   new scenario fails. Core platform scenarios still go in root `features/` + core `test/`.
3. **Implement the addon**:
   - Create `manifest.toml` with `name`, `version`, `depends`, `data`, `code`, and `auto_install`
     set intentionally (`false` for opt-in), plus `[tests]` entries for every addon test/feature.
   - Implement JDM model classes (`Record<T>`, static `_name`/`_inherit`, `fields.*`) and the
     `AddonCode` entry class under `models/`, `controllers/`, and `actions/`; return model classes
     from `modelClasses()`, declare `controllers()`, `serverActions()`, AI contributions and
     optional `ModuleHook` callbacks; delegate overrides with `invokeSuper(...)` and forward
     controller actions through `env.invoke(...)`.
   - Add views/actions/menus in `views/*.xml`, initialization data in `data/*.xml`, demo data in
     `data/*_demo.xml`, ACL in `security/ir.model.access.csv` (no UTF-8 BOM), and browser assets
     under `static/`. Declare XML in `data` and CSS/JS bundles in `[assets]`; for high-UX flows,
     add a `js_class` kanban board and an `ir.actions.client` component registered through
     `window.jodooComponents.register(tag, { mount })`, with dedicated CSS tokens and a
     `[tests] js` test (see `references/webclient-and-sdk.md`, "Addon Browser Components").
   - Keep tests under `tests/java/`, `tests/js/`, and `tests/features/`; never under `static/`.
   - Copy new addon Java and resources into `out/` using the existing build scripts so classpath
     discovery and `Class.forName` work identically in tests and at runtime.
4. **Extend the webclient** (when needed): register core modules with `sdk.define`, use
   `odoo.define` for addon modules and `odoo.patch` for field widgets or view renderers with
   `this._super(...args)`, and declare scripts in the `manifest.toml` `[assets]` table.
5. **Verify**: confirm every `[tests]` declaration points to an existing file under `tests/`;
   run `./run-tests.sh` (full gate), `bash -n` on shell scripts, `node --check` on every
   JS asset, XML well-formedness, and a host smoke test for route/enablement changes. Update
   `README.md`, `AGENTS.md`, and `docs/*` counts and behavior descriptions.
6. **Commit in logical units**: group interdependent core/web classes, each addon package
   (including its features, tests, and `[tests]` manifest declarations), and documentation into
   separate English Conventional Commits; verify each commit's compile/gate boundary before
   moving on.

## Scripts

```bash
bash skills/jodoo-addon-dev-assistant/scripts/verify_addon.sh addons/<name>
bash skills/jodoo-addon-dev-assistant/scripts/scaffold_addon.sh <name> --author "<author>"
```

`verify_addon.sh` performs deterministic static checks on an addon directory and is **not** a
substitute for `./run-tests.sh`. `scaffold_addon.sh` writes a minimal Odoo-layout skeleton to a
target directory and refuses to overwrite an existing addon.

## Definition of Done

- [ ] Addon follows the Odoo physical layout with `manifest.toml`, no `.py` files, and owns its
      complete resource set: Java code, views/data/security/i18n/static assets, docs, and
      `tests/features`, `tests/java`, `tests/js` as applicable.
- [ ] Addon-specific Gherkin specifications live under `addons/<name>/tests/features/` and each
      scenario has a 1:1 `@Test` in `addons/<name>/tests/java/`; nothing addon-specific is placed
      in core `features/` or `test/` and addon classes are absent from `TestSuite.CLASSES`.
- [ ] Every addon test and feature file is declared in `manifest.toml` `[tests]` (`java`, `js`,
      `features`) and discovered by `./run-tests.sh` / `run-js-tests.sh`; test files stay under
      `tests/`, never under `static/`, and are never served over HTTP.
- [ ] Business logic lives in compiled Java JDM model classes and `AddonCode`; no new declarative JSON business steps.
- [ ] `manifest.toml` `code` names match public no-arg Java classes whose `addon()` equals the
      manifest name; `auto_install` is explicitly chosen and opt-in addons are inactive until enabled.
- [ ] Model classes are returned from `modelClasses()` or listed in `manifest.toml` `model_classes`;
      CRUD overrides delegate with `invokeSuper(...)`; controllers and hooks use `Env`.
- [ ] Extension classes declare static `_inherit`, are additive, target a model the addon does not
      own, and are withdrawn on uninstall while the target model's records survive; their
      features/tests live in the extending addon.
- [ ] Declared `MODEL` / `RECORD` calls match the dispatcher contract (public static `Env` method
      with no `self` field reads versus public instance method on a non-empty recordset) across
      every entry point the addon exposes.
- [ ] ACL CSV, XML, and JS assets parse cleanly; browser assets stay CSP-safe and self-contained.
- [ ] 1:1 Gherkin scenario and BDD `@Test` added; `./run-tests.sh` passes with zero failures.
- [ ] Safety-critical invariants (if applicable) have a precise statement, documented
      assumptions/out-of-scope boundary, and an honest proof or proof attempt record.
- [ ] Documentation and counts synchronized; static checks and any claimed runtime smoke test
      were actually executed; work committed in logical English Conventional Commits.
