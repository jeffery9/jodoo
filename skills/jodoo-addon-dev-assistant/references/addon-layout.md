# Addon Physical Layout and Discovery

## Standard Directory Structure

`addons/project` is the reference implementation. An addon mirrors the Odoo layout with compiled
Java in place of Python:

```text
addons/<name>/
├── manifest.toml                     # Odoo-style __manifest__.py equivalent (required)
├── README.rst                        # Package layout and installation notes
├── DESCRIPTION.rst                   # Application description
├── icons/icon.png                    # Application icon (binary, served verbatim)
├── models/<Name>Models.java          # AddonCode: modelClasses(), hooks; JDM Record<T> classes
├── controllers/<Name>Controllers.java # AddonCode: controllers()
├── views/<name>_views.xml            # Views, actions, menus
├── data/<name>_demo.xml              # Demo records (loaded only on installDemo)
├── security/ir.model.access.csv      # Access declarations (parsed/validated)
├── security/<name>_security.xml      # Record rule declarations (parsed/validated)
├── i18n/<name>.pot                   # Translation template (discovered)
├── tests/
│   ├── features/*.feature            # Addon-owned BDD specifications ([tests] features)
│   ├── java/**/*.java                # Addon-owned Java/BDD tests ([tests] java)
│   └── js/*.test.js                  # Addon-owned JavaScript tests ([tests] js)
└── static/
    ├── description/index.html        # Customer-facing description page
    └── src/{css,js}/                 # Declared browser assets
```

Every addon owns the specifications and tests for its own behavior: keep them in `tests/`, never
under `static/`, and never add addon-specific scenarios to the core `features/` tree or addon test
classes to `TestSuite.CLASSES`. The addon's `README.rst` and `DESCRIPTION.rst` also live in its
package.

Never add `.py` files. Declarative `models/*.json` and `controllers/*.json` are a frozen
compatibility path; prefer Java under `models/` and `controllers/`.

## `manifest.toml` Contract

`AddonPackage.manifest` (`src/jodoo/core/module/AddonPackage.java`) parses a flat TOML subset
(string, boolean, and string-list values). `name` and `version` are required, and `name` must
equal the directory name.

| Key | Default | Purpose |
| :--- | :--- | :--- |
| `name`, `version` | required | Module identity and version |
| `summary`, `short_desc`, `description`, `author`, `license`, `category` | empty / `AGPL-3` | Catalog metadata projected into `ir.module.module` |
| `application` | `false` | Show as an application in `/web/apps` |
| `installable` | `true` | Set `false` to exclude from installation |
| `sequence` | `100` | Install tie-breaker alongside dependency depth |
| `icon` | empty | Path to PNG, typically `icons/icon.png` |
| `auto_install` | `false` | Install on a fresh store unless explicitly disabled |
| `depends`, `excludes` | `[]` | Dependency topology and mutual exclusion |
| `code` | `[]` | Fully-qualified compiled `AddonCode` class names |
| `models`, `controllers` | `[]` | Legacy JSON declaration paths (compatibility only) |
| `data`, `demo` | `[]` | XML initialization data and on-demand demo data |
| `[assets]` | empty | Bundle name to ordered path list; extension selects css/scss/js/xml, inline tables carry directives |
| `[tests]` (`tests.java`, `tests.js`, `tests.features`) | empty | Addon-owned test declarations: `tests/java/` + `.java`, `tests/js/` + `.test.js`, `tests/features/` + `.feature` |

`data` XML uses `<record id="..." model="...">` with `<field name="...">` values; an unprefixed
`id` is attributed to the current addon, and `ref="module.xmlid"` resolves through `XmlIds`.
`security/ir.model.access.csv` is parsed with UTF-8 BOM stripped; `security/*.xml` and `i18n/`
are discovered and validated but do not implicitly write ACL rows or record rules.

An addon that ships tests or BDD specifications declares every file in `manifest.toml`:

```toml
[tests]
java = ["tests/java/jodoo/addons/<name>/FeatureBddTest.java"]
js = ["tests/js/<name>.test.js"]
features = ["tests/features/<name>.feature"]
```

`AddonPackage.tests(addon)` validates these paths fail-closed (required prefix/suffix, no absolute
paths, `..`, backslashes, `//`, unknown keys/extensions, or symlink escapes) and returns them in
deterministic order. `host/AddonTests.java <java|js|features>` lists the declared paths;
`TestRunner.discover` compiles and loads declared addon Java from `out-test`, `run-js-tests.sh`
runs declared addon JS tests, and each addon feature maps 1:1 to `@Test` cases in its addon Java
tests. Addon test classes are never listed in `TestSuite.CLASSES`, and `*/tests` is never copied
to `out/addons` or served by `WebApp`.

## Discovery, Activation and Persistence

1. `AddonPackage.discover()` scans `/addons/` on the classpath (with `/addons/index.txt` fallback).
2. `AddonPackage.manifest(name)` records `code` names in `ModuleManifest.codeClasses` **without**
   calling `Class.forName` or instantiating anything.
3. `AddonPackage.registerAll(modules)` registers all discovered manifests; `host/JodooServerMain`
   then calls `modules.restore(store)`.
4. `ModuleManager.restore(store)` reads `ir.module.module` states: persisted `installed` modules
   are installed, persisted non-installed names are excluded from `auto_install`, and a fresh
   store installs all `auto_install` modules.
5. `ModuleManager.hooksFor`, `defsFor`, and `ownedModels` resolve `AddonPackage.code(name)` only
   for modules in the active install order, so disabled addon classes are never loaded.
6. `ModuleGraph.order` computes topological install order with `(sequence, name)` tie-breaking;
   `install`, `enable`, `uninstall`/`disable`, and `upgrade` each publish one atomic `Registry`
   generation and notify `/admin` and `ir.module*` listeners.

A new addon that should be opt-in sets `auto_install = false` (or omits the key). Activate it
via `POST /admin {"action":"enable_module","module":"<name>"}`, `ir.module.module.button_immediate_install`,
or `ModuleManager.install(...)`. Uninstalling removes the module's data rows, method layers,
controller routes, and owned-model rows.

## Build and Asset Serving

`run-tests.sh`, `run-server.sh`, and `docker/Dockerfile` compile `src/`, copy non-Java resources
into `out/`, clean stale `out/addons`, compile every `addons/**/*.java` against `out/`, and copy
all addon files to `out/addons/`. A newly added Java class is therefore on the classpath before
`Class.forName` runs.

`WebApp` serves `/web/addons/<addon>/<path>` only for installed addons, restricted to declared
`static/` files and `icons/icon.png`, with path-traversal guards and binary `byte[]` passthrough.
`/web/bootstrap` returns `assets` in module install order; `app.js` loads CSS links and appends
JS `<script>` tags sequentially after boot.
