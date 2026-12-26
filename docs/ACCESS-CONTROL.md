# Access Control

`jodoo` implements Odoo-style three-layer access control over model, field and record dimensions. The capability is **opt-in** with the Odoo base `res.*` family (`RegistryPresets.withResModels` and `RpcServer(..., resModels=true)`), which registers `ir.model.access` and `ir.rule`, plus `FieldDef.groups` / `ir.model.fields.groups` metadata. When no `AccessControl` implementation is attached, the ORM behaves exactly as before.

## 1. Architecture and SPI

`orm` never depends on `ir`. The ORM defines a small SPI in `src/jodoo/core/orm/AccessControl.java`; `src/jodoo/core/ir/AclService.java` implements it and is attached through `Env.withAcl(AccessControl)` (or automatically by `RpcServer` when `ir.model.access` and `res.*` are loaded). `Env` short-circuits all hooks when `acl == null` or `uid == Env.SUPERUSER_ID` (1).

`Env.withUser(int)`, `Env.withAcl(AccessControl)` and `Env.sudo()` return identity views sharing one transaction state (`undo` log, compute `todo`, constraint `checks`), matching Odoo's `sudo()` semantics: privilege changes do not split the transaction.

`AclService` reads every rule and metadata row through an internal root `Env` (uid 1, no ACL), so ACL evaluation never recurses into itself and is never blocked by the caller's own permissions. Search/domain evaluation also uses the root view after explicit field-level checks, mirroring Odoo's SQL-level domain evaluation.

## 2. Model Layer: `ir.model.access`

Declared in `src/jodoo/core/ir/AclDefs.java`: `name` (required), `active` (default `true`), `model_id` (`ir.model`, required, `ondelete=cascade`), `group_id` (`res.groups`, `ondelete=restrict`), and `perm_read` / `perm_write` / `perm_create` / `perm_unlink` (booleans default `false`).

Semantics:

1. **Default deny**: a non-superuser with no matching active rule for `(model, mode)` receives `AccessError` (`src/jodoo/core/orm/AccessError.java`), whose message includes the uid, mode, model and the names of groups granting that mode.
2. A rule matches when `active`, `perm_<mode>` is true, `model_id` resolves to the target `ir.model` row, and `group_id` is either empty (global grant) or in the user's transitive group closure over `res.groups.implied_ids`.
3. `uid == 1` and `Env.sudo()` bypass model ACLs entirely.

Enforced on `read`, `create`, `write`, `unlink`, `search`, `searchCount`, `searchRead`, `readGroup`, `nameGet`, `nameSearch` and `invoke`.

## 3. Field Layer: `FieldDef.groups`

`FieldDef` carries an ordered `List<String> groups` of group xmlids (or numeric group ids), exposed as `groups` on `ir.model.fields` (comma-separated `TEXT`, consistent with `depends`/`selection` metadata serialization). `FieldDef.fromMap` and `MetaModelCodec` round-trip the attribute, including `/admin` field declarations and `meta_reload`.

Semantics:

1. A field without `groups` inherits only the model-level decision. A field with `groups` requires the user's group closure to contain at least one listed xmlid or numeric group id; xmlids are resolved from `ir.model.data` rows targeting `res.groups`.
2. `fields_get` (JSON-RPC) returns only visible fields. `read` / `Env.invoke` reject explicit access to a restricted field with `AccessError`; `searchRead` silently omits restricted columns from returned rows.
3. `create` and `write` reject payloads containing restricted fields and roll back through the `Env` undo log. `_inherits` proxy fields are validated on their delegate model during the delegated create/write.
4. Search domains referencing unreadable fields are rejected before evaluation, preventing inference through domain filtering.
5. `uid == 1` and `Env.sudo()` bypass field restrictions.

## 4. Record Layer: `ir.rule`

Declared in `AclDefs.java`: `name`, `active` (default `true`), `model_id` (`ir.model`, required, `ondelete=cascade`), `groups` (`res.groups`, M2M), `domain_force` (`TEXT`), and `perm_read` / `perm_write` / `perm_create` / `perm_unlink` (booleans default `true`).

`AclService.parseDomain` accepts Odoo single-quoted tuple domains and JSON domains, with restricted context substitution:

| Expression | Replaced with |
| :--- | :--- |
| `user.id` | `env.uid` |
| `user.company_id.id`, `user.company_id` | user's primary `company_id` |
| `company_ids` (RHS position) | `res.users.company_ids` |
| `user.all_group_ids` | transitive `res.groups` closure |

Unsupported Python expressions (`user.has_group(...)`, `time.*`, etc.) are rejected with `IllegalArgumentException` rather than evaluated.

Rule selection and combination follow Odoo 19 `IrRule._compute_domain`:

1. Select active rules for `(model, mode)` whose `groups` is empty (global) or intersects the user's group closure.
2. Global rule domains are AND-ed together; group rule domains are OR-ed into one domain; that OR result is AND-ed with the global domains. With no active rules the effective domain is `TRUE` (`[]`).
3. `read` / `write` / `unlink` require every target id to match the combined domain, otherwise `AccessError`. `create` evaluates the newly inserted row and rolls back on failure. `search` / `searchCount` / `searchRead` / `readGroup` / `nameGet` / `nameSearch` apply the combined domain as a filter so invisible records are never returned.
4. `uid == 1` and `Env.sudo()` bypass record rules.

## 5. JSON-RPC Identity

`RpcServer.handleJsonRpc` resolves the caller uid from `params.context.uid` (or `params.uid`), defaulting to `1`, and constructs the `Env` via `Env.bootstrap(reg, store, uid, acl)`. Bootstrap defaults/computes always run as root, so schema backfill is never blocked by ACLs.

```json
{"jsonrpc":"2.0","method":"call_kw","params":{
  "model":"res.partner","method":"search_read",
  "args":[[],["name","email"]],
  "context":{"uid":2}
}}
```

## 6. API Tokens (R42)

`http.ApiTokenService` issues identity-scoped credentials stored in `res.users.apikeys`. A token belongs to a `res.users` row; Odoo's employee/user separation keeps `hr.employee.user_id` as the only bridge. `issue(root, userId, name, scope, expiresAt)` returns an opaque 32-byte hex secret once and persists only its SHA-256 hex digest in the masked `key_hash` field, plus `scope` and `expiration_date`. Ordinary `read` / `searchRead` never expose the hash; internal verification uses `Env.readRaw` on a root `Env`.

Hostile bearer input is bounded by `http.TokenRateLimiter`, owned by each `RpcServer` rather than by process-global state. Buckets are keyed by the SHA-256 digest of the presented credential; after 5 failures within 60 seconds that credential short-circuits to 401 before the hash store is scanned, a successful authentication clears its bucket, and tracking is capped at 1024 buckets with a credential-free `describe()`. Neutralization rejections are not counted as hostile input.

Token hashes and audit rows are per-database: a token issued in one `DatabaseManager` holder cannot authenticate another holder because each database owns its `RegistryManager` and `Store`. `features/access_tokens.feature` locks this with `DatabaseManager.dispatch("db=beta")` / `("db=alpha")` regression on `/jsonrpc`, and the host applies the `server.apiTokensEnabled` key to each database view through `RpcServer.withApiTokens`.

Lifecycle auditing stays bounded: `res.users.apikeys.log` records `issue`, `rotate` and `revoke` with the key id, owning uid, action, timestamp and a 128-character name detail, but never a secret or hash. Rotation writes its two rows inside the same `Env.inTransaction` as the replace, so a rejected rotation rolls the audit back. Ordinary successful `authenticate` calls do not append a log row; they advance the `last_used` DATETIME on the matched key, so per-request authentication cannot grow the audit log without bound.

Token authentication is an explicit opt-in behind the strict `server.apiTokensEnabled` startup key (default `false`, `JODOO_SERVER_APITOKENSENABLED`). `JodooServer` applies `config.apiTokensEnabled()` to `RpcServer.withApiTokens`, and `host.JodooServerMain` applies the same key to each `DatabaseManager` database view. Direct programmatic `RpcServer` construction keeps its `res`-model default, but a started server never accepts a bearer token without the key.

`authenticate(root, authorization, requiredScope, nowMillis)` first calls `Neutralization.assertInboundAllowed(root, "auth.api_token")`, so a neutralized database rejects token-authenticated integrations before any hash comparison; `RpcServer.authorize` converts that `NeutralizedException` into a 401 on `/jsonrpc` and `/admin`. It then accepts only `Authorization: Bearer <64 lowercase hex>`, compares hashes with `MessageDigest.isEqual`, and fails closed on malformed headers, unknown hashes, expired rows and mismatched scopes. An empty stored scope grants every scope; `rpc` and `admin` are the built-in scopes. `revoke` unlinks the row, so revocation takes effect on the next request without any cache; `rotate` replaces a token inside one `Env.inTransaction`, so a rejected issue rolls the revocation back.

`RpcServer.authenticatedUid` (via `authorize`) resolves a bearer token before falling back to the R22 session store. `JodooServer` forwards the `Authorization` header to `/jsonrpc` and `/admin`; `/web` remains session-only. The resolved uid is propagated into `params.context.uid`, so three-layer ACL applies with no `sudo()` and a forged uid returns 401. `/admin` additionally requires `uid == 1`. `authMode=none` keeps its no-auth behavior for callers that send no header, while any supplied bearer token must be valid. Feature spec: `features/access_tokens.feature`, `AccessTokensBddTest.java`.

## 7. Known Boundaries

- Token scopes are route-level (`rpc`, `admin`), not a per-method/tool allowlist; the high-entropy opaque secret is stored as an unsalted SHA-256 digest rather than through `PasswordHasher`, which remains reserved for human passwords.
- TLS is host-level configuration; interactive `/web` routes use R22 session cookies, API routes may use R42 bearer tokens, and `authMode=none` leaves the uid supplied by the caller's RPC context.
- No Python `safe_eval`: only the literal domain forms and context variables listed in §4 are supported; Python expressions are rejected explicitly.
- No `_inherits` parent-rule propagation into Odoo's `Domain(parent_field, 'any', domain)` form, and no `ir.rule` self-application guard (`_check_model_name`).
- `ir.model.fields.groups` is a comma-separated `TEXT` xmlid list rather than Odoo's `ir_model_fields_group_rel` M2M table, avoiding a projection cycle when `withIrModels` runs without `res.*`.
- Rules are read live on every operation; there is no ACL cache invalidation layer.
- Service-coordinated derived writes (`ResAdmin`, `AttachmentService`, `IrModuleService`) use the caller's `Env`; a user granted `create` without `write` on those models may be denied during derived synchronization unless the corresponding write rule is also granted.

## 8. Verification

`features/access_control.feature` defines 27 Gherkin scenarios (1:1 with `test/jodoo/core/bdd/AccessControlBddTest.java`) and `features/access_tokens.feature` defines 12 (1:1 with `AccessTokensBddTest.java`); `test/jodoo/core/ir/AclServiceTest.java` adds unit coverage for domain parsing, rule combination and metadata round-trip. Full gate: `./run-tests.sh` → **945 Java / 139 JS PASS**.
