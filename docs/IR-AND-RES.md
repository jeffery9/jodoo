# jodoo IR Infrastructure and Odoo Base `res.*`

> This is an **internal technical document** of jodoo explaining the `ir.ui.view` / `ir.ui.menu` / `ir.actions*` infrastructure and the Odoo base `res.*` family, including derived fields and service-coordinated synchronization. All descriptions correspond to the current implementation in `src/jodoo/core/` and are consistent with `AGENTS.md` §3 core invariants (especially 13 and 14) and §5 known semantic boundaries.
>
> **Path convention**: all source, specification, and script paths are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`).

## 0. Scope and Opt-In Entry Points

Two opt-in infrastructure families sit on top of the core and meta-model:

- **IR infrastructure** (`jodoo.core.ir`): `RegistryPresets.withIrModels(base)` injects `MetaModelDefs.defs()`, `IrDefs.defs()`, and `IrModuleDefs.defs()` into `baseDefs` (`src/jodoo/core/http/RegistryPresets.java:25-30`).
- **Odoo base `res.*`** (`jodoo.core.res`): `RegistryPresets.withResModels(base)` injects meta, IR, `ir.module*`, and `ResDefs.defs()` (`RegistryManager.java:49-56`).

`RpcServer` enforces `metaModels → irModels → resModels` and instantiates `IrAdmin` and `ResAdmin` when enabled (`src/jodoo/core/RpcServer.java:59-71`). Both families are declared as `base` `ModelDef` contributions and are therefore protected by meta-model `state=base` and survive `meta_reload` (`AGENTS.md` §3 invariants 13–15).

---

## 1. IR Declarative Models and Validation

`IrDefs` (`src/jodoo/core/ir/IrDefs.java:15-62`) declares 12 models: `ir.ui.view`, `ir.ui.menu`, `ir.actions.actions`, `ir.actions.act_window`, `ir.actions.act_window.view`, `ir.actions.act_window_close`, `ir.actions.act_url`, `ir.actions.client`, `ir.actions.server`, `ir.actions.report`, `ir.actions.todo`, and `ir.attachment`.

- `VIEW_TYPES` (`IrDefs.java:30-31`): `list`, `tree` (legacy alias of `list`), `form`, `graph`, `pivot`, `calendar`, `kanban`, `search`, `qweb`.
- `TARGETS` (`IrDefs.java:32`): `current`, `new`, `fullscreen`, `main`.
- `ACTION_MODELS` (`IrDefs.java:33-36`): the six executable action descriptor models (excluding `ir.actions.actions` and `ir.actions.todo`).
- Action subtypes use prototype inheritance with separate storage; `ir.ui.menu.action` and `ir.actions.todo.action` use `FieldType.REFERENCE` (`model,id`) rather than a shared `ir.actions.actions` sequence (`AGENTS.md` §5).

`IrAdmin` (`src/jodoo/core/ir/IrAdmin.java:14-142`) is the validation and HTTP adapter. `validateAndCreate` / `validateAndWrite` dispatch semantic checks before `Env.create`/`Env.write`: `ViewService.checkInheritance` for `ir.ui.view`, `MenuService.checkParent` for `ir.ui.menu`, `ActionService.validateActWindow` for `ir.actions.act_window`, `ActionService.validateActWindowView` for `ir.actions.act_window.view` (`IrAdmin.java:30-82`), and `AttachmentService` for `ir.attachment`. `IrAdmin.handleRpc` routes those plus `get_view`, `combined_arch`, `load_menus`, `get_action`, `get_views`, `get_bindings`, `generate_access_token`, and `create_unique` (`IrAdmin.java:84-118`); `IrAdmin.handle` serves `/admin get_ir_models`, `get_view`, `load_menus`, `get_action`, and `get_bindings` (`IrAdmin.java:120-142`).

---

## 2. `ir.ui.view` Semantics

`ViewService` (`src/jodoo/core/ir/ViewService.java:42-387`) implements view selection, arch validation, and xpath inheritance using only JDK DOM/XPath APIs.

### 2.1 Default View Selection

`defaultView(env, model, viewType)` (`ViewService.java:45-63`) returns the lowest-priority active `primary` view for `(model, type)`, breaking ties by name and id; returns `0` when none exists. `getView(env, model, viewType, viewId)` resolves `viewId == null || viewId == 0` through `defaultView`, rejects missing defaults, and returns a descriptor with `id`, `name`, `type`, `model`, `priority`, `mode`, `arch` (combined), and optional `xmlid` (`ViewService.java:108-125`).

### 2.2 Combined Arch

`combinedArch(env, viewId)` (`ViewService.java:65-106`):

1. Follows `inherit_id` from `viewId` to the root via `chainToRoot` (rejecting cycles), then parses the root `arch`.
2. Collects all active `extension` views transitively inheriting from the root, computes each one's inheritance depth, and sorts by **depth (root-level specs first) → priority → name → id** (`ViewService.java:73-100`).
3. Applies each extension's top-level specs with `applySpecs` (`ViewService.java:227-234`).
4. If `viewId != rootId` and the view's `mode` is `primary`, applies the primary view's own specs last (`ViewService.java:102-104`); serializes the resulting DOM without an XML declaration (`ViewService.java:366-377`).

`applySpec` (`ViewService.java:236-273`) supports five `position` values (default `inside`): `inside`, `after`, `before`, `replace`, and `attributes` (`<attribute name="...">` sets `value` or text content, or removes the attribute when blank, `ViewService.java:275-288`). Locators come from `expr` or `name` (expanded to `.//*[@name='...']`, `ViewService.java:320-326`). A missing locator or invalid xpath raises `IllegalArgumentException`.

### 2.3 Validation and XML Safety

`validateArch` (`ViewService.java:127-151`) requires extension arch to contain xpath/position specs with valid xpath compilation, and primary arch to have an allowed root tag for its `viewType` (`allowedRoots`, `ViewService.java:213-225`), no duplicate `id` attributes, and no `xpath` tags. `checkInheritance` (`ViewService.java:153-184`) rejects inheritance cycles, invalid `mode` values (only `primary` / `extension`), and invalid arch. `parseArch` (`ViewService.java:347-364`) disables DOCTYPE declarations, external general/parameter entities, XInclude, and entity expansion, and treats SAX parse errors as exceptions.

---

## 3. `ir.ui.menu` Semantics

`MenuService` (`src/jodoo/core/ir/MenuService.java:19-121`):

- `completeName(env, menuId)` reads the computed `complete_name` field (`MenuService.java:22-26`); `action(env, menuId)` parses the `REFERENCE` action via `Values.parseReference` (`MenuService.java:28-32`).
- `checkParent(env, parentId, selfId)` walks the `parent_id` chain and rejects cycles (`MenuService.java:34-47`). `IrDefs` declares `parent_id` with `ondelete="restrict"` and a `complete_name` compute expression.
- `loadMenus(env)` (`MenuService.java:49-92`) filters active menus, sorts by `(sequence, id)`, builds a parent→children map, assigns `app_id` from each root menu (`assignApp`, `MenuService.java:94-98`), drops nodes orphaned by an inactive ancestor, and returns `{root: "root", menus: {...}}`. Each node carries `id`, `name`, `parent_id`, `app_id`, `action_model`, `action_id`, `xmlid` (when `ir.model.data` is registered), `web_icon`, and `children` (`MenuService.java:100-114`).

---

## 4. `ir.actions*` Semantics

`ActionService` (`src/jodoo/core/ir/ActionService.java:21-189`):

- `views(env, actWindowId)` (`ActionService.java:24-56`) implements Odoo `act_window._compute_views`: first takes `ir.actions.act_window.view` bindings ordered by `(sequence, id)`; then inserts `view_id`'s type at the front if that mode is still missing; finally appends `[null, mode]` for remaining `view_mode` entries.
- `descriptor(env, actionModel, actionId)` (`ActionService.java:58-89`) builds the webclient action descriptor: `id`, `type`, `name`, `binding_model_id`, `binding_type`, optional `xmlid`, common fields (`target`, `context`, `domain`, `help`, `path`, `usage`), and subtype-specific fields (`views` for `act_window`; `url`; `tag`/`params`/`res_model`; `state`/`code`/`method`/`value`/`model_name`; report fields). `resolve(env, xmlid)` resolves an external ID through `XmlIds.ref` and delegates to `descriptor` (`ActionService.java:91-95`).
- `bindings(env, resModel, bindingType)` (`ActionService.java:97-115`) resolves `resModel` to its `ir.model` id and returns descriptors of all action subtypes (except `act_window_close`) whose `binding_model_id` matches, optionally filtered by `binding_type`, sorted by name.
- `validateActWindow` (`ActionService.java:117-133`) requires a non-blank `view_mode` with no duplicates, blanks, or unsupported types, and a concrete `res_model` when present. `validateActWindowView` (`ActionService.java:135-147`) enforces unique `(act_window_id, view_mode)`. `validateClient` and `normalizeClientVals` implement Odoo `ir.actions.client` semantics: `tag` is bounded (`<=128` chars, `[A-Za-z0-9_.:/-]`, no `__` prefix), `context` and `params` are bounded JSON-object dicts (serialized on write, exposed as a parsed `params` dict in the descriptor while `context` stays an Odoo expression string), and `res_model` must exist. `IrAdmin.validateCreate` / `validateWrite` route all client-action checks (`IrAdmin.java:52-92`).

### Server Action Execution

`ServerActionService` (`src/jodoo/core/ir/ServerActionService.java`) executes and validates `ir.actions.server` rows without Python or runtime compilation. The `run` method layer on `ir.actions.server` delegates to `execute(env, actionId, context)`, so JSON-RPC `{"model":"ir.actions.server","method":"run","args":[[id], context]}` and `/web/action/run` share the same semantics.

| `state` | Payload | Execution |
| :--- | :--- | :--- |
| `code` | `code` | An authored **code block** interpreted by `ServerActionCode`, or a dotted handler name resolving to a compiled Java `ServerActionHandler` published by an installed addon through `AddonCode.serverActions()` on the caller's pinned generation |
| `object` | `method` | Invokes the named method on `active_model` (or `model_name`) through `Env.invoke`, reaching compiled Java method layers and declarative `AddonMethod` chains |
| `formula` | `value` | Evaluates the pure-Java `Expr` language against each active record |
| `multi` | `child_ids` | Runs child actions ordered by `(sequence, id)`, short-circuiting when a child returns an `ir.actions.*` descriptor; execution tracks a path set to reject cycles |
| `email` | — | Storable for Odoo data compatibility, rejected at execution with `state email is not supported` |

#### Code Block Language

`ServerActionCode` (`src/jodoo/core/ir/ServerActionCode.java`) is a pure-JDK interpreter for
Odoo-style Python-shaped code blocks written directly in `ir.actions.server.code`. It parses
indentation-delimited statements (`if`/`elif`/`else`, `for`, `return`, `pass`, assignments,
expression statements), literals (`True`/`False`/`None`, strings, numbers, lists, dicts with
bracket-aware line continuation), operators (`or`, `and`, `not`, `in`, comparisons, arithmetic),
and member/index/call chains. No Python interpreter, Java compilation, dynamic class
generation, or reflection into host classes is involved.

Bindings available in a code block: `env` (`EnvApi`: `model(name)`, `ref(xmlid)`, `log(value)`,
`uid`), `model` (`ModelApi`: `create`, `search`, `browse`, `search_read`, `read_group`, `count`,
`invoke`), `records` (`RecordSetApi`: `ids`, `write`, `unlink`, `read`, `ensure_one`, `mapped`,
`action`, iterable as single `RecordApi` values), `record` (`RecordApi`: `id`, field access,
`write`, `unlink`, `action`), `uid`, `user`, `context`, `action`, `active_model`, `active_ids`,
`active_id`, and functions `log`, `today`, `str`, `int`, `float`, `len`, `sum`, `abs`.
Field assignment (`record.state = 'done'`) writes through `Env`; returning an `ir.actions.*`
dict hands an action descriptor back to the webclient. Execution is bounded by 10,000 steps
and 1,000 iterations per loop, and validation checks syntax plus declared variable bindings
before create/write.

`validate` is wired into `IrAdmin.validateAndCreate` / `validateAndWrite`: it requires a non-blank `code` for `code`, a non-blank `method` for `object`, a parseable `value` for `formula`, non-empty `child_ids` for `multi`, and rejects cyclic child chains on write. Handlers are immutable entries of `Registry.serverActions`, composed by `RegistryManager.setModuleDefs(defs, handlers)` and restored by `rollback` from the previous generation; `AddonPackage.serverActionHandlers` merges `ServerActionSpec` entries from installed addons only, so uninstalling an addon withdraws its handlers at the next generation. Every execution uses the caller's `Env`, enforcing model, field and record access rules and generation isolation. `ServerActionContext` carries `env`, `actionId`, the raw action row, `activeModel`, `activeIds`, and arbitrary caller context values.

---

## 5. `ir.attachment` Semantics

`ir.attachment` is declared in `IrDefs` (`src/jodoo/core/ir/IrDefs.java:252-284`) with Odoo 19's core fields: `name` (required), `description`, `res_name`, `res_model`, `res_field`, `res_id`, `type` (`url` / `binary`, default `binary`), `url` (max 1024 characters), `public`, `access_token`, `datas`, `db_datas`, `store_fname`, `file_size`, `checksum`, `mimetype`, and `index_content`. `AttachmentService` (`src/jodoo/core/ir/AttachmentService.java`) coordinates validation and all derived fields (`AGENTS.md` §3 invariant 21).

### 5.1 Content and Derived Metadata

Binary content enters as a Base64 `datas` or `db_datas` string (both synchronized to the same normalized value; conflicting values or invalid Base64 are rejected). `AttachmentService` recomputes `checksum` (SHA-1 hex, 40 characters), `file_size` (decoded byte count), `mimetype` (explicit value normalized to lowercase, otherwise inferred from `name` / `url` extension, defaulting to `application/octet-stream`), and `index_content` (printable ASCII runs of at least four characters from `text/*` and `application/json` content). A `binary` attachment without content receives the empty-content SHA-1 `da39a3ee5e6b4b0d3255bfef95601890afd80709` and size `0`; a `url` attachment carries no binary content and therefore no checksum or size.

Client-supplied `checksum`, `file_size`, `index_content`, `res_name`, and `store_fname` are ignored on create and write, and direct writes to those fields are overwritten by the service. HTML, XHTML, XML and SVG mimetypes are downgraded to `text/plain` to avoid serving active content (`AttachmentService.mimetype`). `type=url` requires a non-blank `url`.

### 5.2 Resource Linkage and Self-Reference

`res_model` / `res_id` attach an attachment to any concrete model record. `res_id` requires `res_model`, the target model must exist and be concrete, the target record must exist, and `res_name` is computed from `env.nameGet`. An attachment cannot reference itself (`res_model=ir.attachment` with `res_id=id`); the enclosing `Env.inTransaction` rolls back the create or write, leaving `generation` and existing rows unchanged. When `withResModels` is enabled, `ResDefs.attachmentCompany()` extends `ir.attachment` via `_inherit` with `company_id` (`MANY2ONE` → `res.company`, `ondelete=set_null`); `withIrModels` alone keeps `ir.attachment` free of `res.company` dependency.

### 5.3 Semantic Methods and RPC

`ir.attachment` exposes `generate_access_token` (idempotent UUID per attachment, reusing any existing token) and `create_unique` (reuses an existing attachment matching `checksum`, `file_size`, and `mimetype`, otherwise creates one). `IrAdmin` routes `create`/`write` through `AttachmentService` and dispatches both semantic methods; `ModelDef.method` layers bind the same methods for `Env.invoke`. `/admin get_ir_models` includes `ir.attachment` and all its derived fields project into `ir.model.fields` under `state=base` and survive `meta_reload`.

---

## 6. Odoo Base `res.*` Declarations

`ResDefs` (`src/jodoo/core/res/ResDefs.java:17-67`) declares 30 concrete model names in `names()` (including `res.*` and `change.password.*` wizard models) plus three `ModelDef.mixin` declarations: `format.address.mixin`, `format.vat.label.mixin`, and `res.users.apikeys.show` (`ResDefs.java:117-130`). Its `defs()` also contributes the `attachmentCompany()` `_inherit` extension that adds `company_id` to `ir.attachment` when `res.*` is enabled (`ResDefs.java:105-113`). `res.partner` inherits the two format mixins and sets `recName("complete_name")` with `_rec_names_search` over `complete_name`, `email`, `ref`, `vat`, `company_registry` (`ResDefs.java:131-138`). `res.users` delegates `res.partner` via `_inherits` with proxy fields (`name`, `email`, `phone`, etc.).

Declarative constraints declared in `ResDefs` and enforced by `Env.flush` include: `res.partner` contact requires `name` (`PartnerService.checkName`, `ResDefs.java:19-24`), parent-chain cycle detection (`PartnerService.checkParent`, `ResDefs.java:27-37`), `res.company` parent cycle (`CompanyService.checkParent`, `CompanyService.java:22-31`), `res.users` case-insensitive unique `login` (`UserService.checkLogin`, `UserService.java:14-26`), `company_id ∈ company_ids` (`UserService.checkCompany`, `UserService.java:29-35`), and `res.groups.implied_ids` cycle detection (`GroupService.checkImplied`, `GroupService.java:19-24`).

---

## 7. Service-Coordinated Derived Fields

Derived fields in `res.*` are **not** computed by `Expr` alone; `ResAdmin` coordinates Java services after `Env.create`/`Env.write` (`src/jodoo/core/res/ResAdmin.java:30-101`).

| Service | Derived Fields / Synchronization | Key Implementation |
| :--- | :--- | :--- |
| `PartnerService` | `company_type` ↔ `is_company`, `commercial_partner_id` (topmost company in parent chain), `contact_address` (from `res.country.address_format`), `complete_name`, VAT label | `syncCompanyType` (`PartnerService.java:87-97`); `syncDerived` refreshes partners and descendants (`PartnerService.java:99-130`); `commercialPartner` (`39-51`), `displayAddress` (`53-77`), `vatLabel` (`79-85`) |
| `CompanyService` | `parent_path` (materialized `id/` path), `root_id`, `bank_ids`, bidirectional address mirroring with `partner_id` across 12 `MIRRORED` fields | `sync` (`CompanyService.java:60-88`), `syncFromPartner` (`90-108`), `parentPath` (`46-53`), `root` (`33-44`) |
| `GroupService` | `implied_by_ids`, `all_implied_ids`, `all_implied_by_ids`, user `all_group_ids`, `share` (membership in `base.group_user`), `has_group` | `sync` (`GroupService.java:52-74`), `allImplied` / `allImpliedBy` / `impliedBy` (`26-50`), `hasGroup` (`76-92`) |
| `UserService` | Defaults `company_ids` from `company_id` on create; delegates `sync` and `has_group` to `GroupService` | `prepareCreate` (`UserService.java:52-57`), `sync` (`37-40`), `hasGroup` (`42-50`) |
| `ResAdmin.syncBankNumber` | `sanitized_acc_number` (strips whitespace/dots/hyphens, uppercases) | `ResAdmin.java:103-108` |

`ResAdmin.validateAndCreate` (`ResAdmin.java:31-73`) auto-creates a `res.partner` when `res.company` has no `partner_id`, prepares `res.users` defaults, and triggers the relevant sync. `validateAndWrite` (`ResAdmin.java:75-101`) applies the same synchronization after updates.

**Important boundary**: direct `Env.create` / `Env.write` bypasses `ResAdmin` and therefore triggers only declarative `Env` constraints, not derived-field synchronization (`AGENTS.md` §5).

---

## 8. HTTP Adapter Surface

| Adapter | `/jsonrpc` semantic methods | `/admin` actions |
| :--- | :--- | :--- |
| `IrAdmin` | `create`/`write`/`unlink` with validation, `get_view`, `combined_arch`, `load_menus`, `get_action`, `get_views`, `get_bindings`, `generate_access_token`, `create_unique` (`IrAdmin.java:84-118`) | `get_ir_models`, `get_view`, `load_menus`, `get_action`, `get_bindings` (`IrAdmin.java:120-142`) |
| `ResAdmin` | `create`/`write`/`unlink` with derived sync, `get_commercial_partner`, `display_address`, `get_vat_label`, `get_root`, `implied_groups`, `implying_groups`, `has_group`, `sync_groups` (`ResAdmin.java:111-141`) | `get_res_models`, `sync_groups`, `has_group` (`ResAdmin.java:144-161`) |

`RpcServer` also exposes the generic ORM methods (`search_read`, `read`, `create`, `write`, `unlink`, etc.), which do not pass through `IrAdmin`/`ResAdmin` validation hooks (`src/jodoo/core/RpcServer.java:106-140`).

---

## 9. Invariant Mapping and Known Boundaries

| `AGENTS.md` §3 Invariant | Corresponding Mechanism Here |
| :--- | :--- |
| 13. IR view and action consistency | §2–§4: deterministic `combinedArch` ordering, `loadMenus` app tree, `_compute_views` precedence, `view_mode` uniqueness, `base` protection |
| 14. Odoo base res consistency | §6–§7: `_inherits` proxy fields, `login` uniqueness, company mirroring, partner hierarchy, `GroupService` closures, `share` |
| 15. ir.module* catalog consistency | §0: `ir.module*` declarations injected alongside IR |
| 21. ir.attachment consistency | §5: content-derived checksum/size/mimetype/index, restricted-mimetype downgrade, self-reference rollback, resource linkage, access tokens, deduplication, `company_id` extension |
| 11. Meta-model isomorphism | §0: IR and `res.*` live in `baseDefs` under `state=base`; Java method layers survive `meta_reload` |

Boundaries retained from `AGENTS.md` §5: view inheritance supports only five xpath positions with no `arch_fs`, translation, or frontend postprocess; `ir.ui.menu` has no `res.groups` visibility filtering or `web_icon_data`; `ir.actions.server` executes compiled Java handlers, model method layers, safe `Expr` formulas and child chains without Python, scripting engines, or runtime code generation; `res.*` has no ACL/record rules, password hashing, currency conversion, or language translation; derived-field refresh requires `ResAdmin` coordination rather than direct `Env` writes. `ir.attachment` stores content as a Base64 string in `datas`/`db_datas` with no filestore, SHA-1 collision GC, image postprocessing, `ir.http` streaming, or ACL/serving-group enforcement; `res_name` and content-derived fields require `AttachmentService` coordination rather than direct `Env` writes.

---

## 10. Code Index and Verification

| Topic | Key Files |
| :--- | :--- |
| IR declarations and services | `src/jodoo/core/ir/IrDefs.java`, `ViewService.java`, `MenuService.java`, `ActionService.java`, `ServerActionService.java`, `ServerActionCode.java`, `ServerActionContext.java`, `ServerActionHandler.java`, `AttachmentService.java`, `IrAdmin.java` |
| res declarations and services | `src/jodoo/core/res/ResDefs.java`, `PartnerService.java`, `CompanyService.java`, `GroupService.java`, `UserService.java`, `ResAdmin.java` |
| HTTP dispatch | `src/jodoo/core/RpcServer.java` |
| Behavioral verification | `test/jodoo/core/ir/IrModelTest.java`, `IrAttachmentTest.java`; `test/jodoo/core/res/ResModelTest.java`; `test/jodoo/core/bdd/IrUiViewBddTest.java`, `IrUiMenuBddTest.java`, `IrActionsBddTest.java`, `IrAttachmentBddTest.java`, `ResPartnerBddTest.java`, `ResCompanyBddTest.java`, `ResUsersGroupsBddTest.java`, `ResMiscBddTest.java`; `features/ir_ui_view.feature`, `features/ir_ui_menu.feature`, `features/ir_actions.feature`, `features/server_action.feature`, `ServerActionBddTest.java`, `features/ir_attachment.feature`, `features/res_*.feature` |

Verification entry point (required to pass after any production code change):

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh
```
