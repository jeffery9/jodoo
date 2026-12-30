# Odoo `http.Controller` Parity Specification for jodoo

**Status**: Alignment and gap specification (no implementation yet)
**Scope**: Comparing Odoo's `@http.route` / `http.Controller` contract with jodoo's `AddonController` / `AddonRouter` / `RpcServer` HTTP dispatch, and defining the normative requirements to reach a faithful, secure equivalent.
**Related documents**: `docs/WEB-CLIENT-SPEC.md` (`JWC-*`), `docs/ADDON-EXTENSION.md`, `docs/AGENT-HANDOFF-PAGE-SPEC.md` (isolated Page Runtime), `docs/OUTBOUND-EMAIL-IDENTITY.md`, `AGENTS.md` invariants 9 and 22, `features/server_worker.feature`.

## 1. Conclusion and Scope of Equivalence

**jodoo already has an Odoo-style controller layer**; it is not a from-scratch feature. `src/jodoo/core/module/AddonController.java` is explicitly documented as "analogous to `@http.route` on an `http.Controller`". Addons declare routes, the router resolves path parameters and generation-scoped visibility, and dispatch runs on the caller's `Env`.

However, parity is **partial**, and two authentication gaps must be closed before `auth='public'` or `auth='user'` routes can be considered safe:

1. `AddonRouter.callerUid` returns `Env.SUPERUSER_ID` for `auth='public'` instead of a restricted public user.
2. `RpcServer.handleWeb` dispatches `addonRouter.matches(path)` **before** the `authMode=user` session gate, and `AddonRouter.callerUid` reads `uid` from the request body or query when no session uid is passed; `RpcServer.handleController` likewise authorizes but does not pass the authorized uid into `AddonRouter`.

Both allow a client to influence the effective `uid` on routes that should be authenticated or public-only. §4 defines the required fixes.

## 2. Current Architecture

```text
Addon manifest / AddonCode
  manifest.toml [controllers] JSON  ──► AddonController.fromMap()
  AddonCode.controllers()           ──► AddonController.code()
                    │
                    ▼
      AddonPackage.controllers(addon)  (installed addons, code routes first)
                    │
                    ▼
   RpcServer.handleWeb / handleController
      │  authorize() / cookieUid() / headers
      ▼
   AddonRouter.dispatch(method, path, query, body, headers, sessionUid, remoteAddr)
      │  match path -> method check -> callerUid -> Env.bootstrap
      │  handler.handle(Env, Request) | env.invoke(model, ids, method, args) | result template
      ▼
   AddonController.Result(status, contentType, body, headers)
```

Declaration forms supported today:

- **Declarative**: `route`, `methods`, `auth`, `type`, `model`, `method`, `ids`, `args`, `result`, `content_type`; templates `$uid`, `$path`, `$path.*`, `$query`, `$query.*`, `$body`, `$body.*`.
- **Code-defined**: `AddonController.code(addon, route, methods, auth, type, contentType, Handler)`, where `Handler.handle(Env, Request)` receives path params, query, parsed body, headers, `sessionUid`, `rawBody`, `uri`, `remoteAddress`.
- **Path syntax**: Odoo-style `<int:id>` and `<name>` (plus `{name}`), converted to `Pattern` with integer/string capture.
- **Lifecycle**: routes come only from installed addons and follow the `RegistryManager` generation pinned to `Env` at dispatch time; uninstall withdraws routes.

In production use today: `addons/ai/manifest.toml` -> `AiHandoffControllers`, `addons/project/manifest.toml` -> `ProjectControllers`.

## 3. Feature Parity Matrix

| Odoo `http.Controller` / `@http.route` | jodoo equivalent today | Status |
| :--- | :--- | :--- |
| Route declaration with `<int:id>` / `<string>` converters | `AddonController` route `SEGMENT` (`<int:id>`, `<name>`, `{name}`) | Implemented |
| `methods=['GET','POST']` | `methods`, 405 on mismatch | Implemented |
| `type='json'` / `type='http'` | `type`, `content_type`, `Result` | Partial (JSON wrapper and `http` String only) |
| `auth='none' | 'public' | 'user'` | Same three strings on `AddonController` | **Partial / unsafe** (§4.1) |
| `csrf=True|False` | Absent | Missing |
| `request` object (env, params, session, cookies, headers, csrf_token) | `AddonController.Request` (path/query/body/headers/uid/sessionUid/rawBody/uri/remoteAddress) | Partial |
| `request.make_response`, `request.redirect`, `Response` with headers/cookies/status | `AddonController.Result(status, contentType, body, headers)` | Partial (no raw bytes, no cookie helpers) |
| Addon/lifecycle-scoped route registration | `AddonPackage.controllers` over installed addons + generation pinning | Implemented |
| `website=True`, QWeb template rendering | Not present; `docs/WEB-ADDON.md` §699 notes portal-style server QWeb as a separate concern | Out of scope (see `JAH-PORTAL-*` in `docs/AGENT-HANDOFF-PAGE-SPEC.md`) |
| Error handling (401/403/404/405/413/429/500, Problem Details) | `AccessError` -> 403, `IllegalArgumentException` / any `Exception` -> 400 | Partial |
| Route specificity and conflict detection | First match in module install order, code routes before declarative | Partial |
| Session / bearer token authentication | `RpcServer` `SessionStore` + `ApiTokenService` (R42) + `TokenRateLimiter` | Partial (not integrated into `AddonRouter.callerUid`) |

## 4. Normative Gap Requirements

Identifiers `JAC-*` are stable requirement identifiers for this specification.

### 4.1 Authentication and authorization (P0)

**JAC-AUTH-001 — server-derived uid only.** For `auth='user'` routes, the effective `uid` MUST come exclusively from the authenticated HTTP session or a verified R42 bearer token resolved by `RpcServer`, and MUST be passed into `AddonRouter.dispatch` as the authoritative `sessionUid`. `AddonRouter.callerUid` MUST NOT read `uid` from `body`, `context.uid` or `query` for `auth='user'`; a client-supplied `uid` MUST be ignored or rejected when it disagrees with the authenticated principal. A missing or invalid session MUST return `401` before any `AddonController` handler or model method executes. `RpcServer.handleWeb` MUST NOT dispatch an `auth='user'` addon route before this authorization gate. `RpcServer.handleController` MUST forward the authorized uid to `AddonRouter` and MUST NOT fall back to a body/query uid.

**JAC-AUTH-002 — public user, never superuser.** For `auth='public'` routes, the system MUST resolve a dedicated non-privileged public user principal (a normal `res.users` record with explicit minimal groups and ACL, no interactive login and no `sudo`) rather than `Env.SUPERUSER_ID`. `auth='none'` MUST run with `env == null` and MUST NOT be allowed to invoke a `model`/`method` route that requires an `Env`. `auth='public'` MUST still enforce that principal's ACL, field groups, record rules and company scope. No public route may write records unless its grant explicitly allows it.

**JAC-AUTH-003 — per-request Env invariant.** `Env.bootstrap` for a controller route MUST use the registry generation pinned to the current `Env`, the caller's `uid`, and the standard `AccessControl`. Controller handlers MUST NOT elevate with `sudo()` and MUST NOT set or override `uid` (invariant 22). A handler requiring a different principal MUST be rejected and audited.

### 4.2 CSRF and request safety (P0)

**JAC-CSRF-001 — CSRF contract.** Controller routes MUST declare `csrf` (default `true` for `auth='user'`, `false` for `auth='none'`). State-changing methods (`POST`, `PUT`, `PATCH`, `DELETE`) on `auth='user'` routes with `csrf=true` MUST validate a synchronizer CSRF token bound to the session together with `Origin` and Fetch Metadata (`Sec-Fetch-Site`) before invoking the handler. `csrf=false` MUST be permitted only for `auth='none'` routes that verify their own secret, signature or token (for example webhook ingestion), and MUST be audited. `AddonController.Request` SHOULD expose the validated CSRF token to handlers that render forms.

**JAC-REQ-001 — bounded request parsing.** `parseBody` MUST enforce a configurable maximum body size, reject malformed JSON with `400` for declarative routes and pass a safe invalid marker only to code handlers that explicitly opt in; `parseQuery` MUST deduplicate or reject duplicate parameter keys that could conflict with `uid` or `session` parameters. Raw body and headers MUST be bounded and never logged with secrets. Hostile input MUST produce a bounded error and never panic.

### 4.3 Response, error and request surface (P1)

**JAC-RESP-001 — response parity.** `AddonController.Result` MUST support `status`, `contentType`, `body` (String), `raw` (byte[] for binary responses), and `headers` (including `Set-Cookie`, `Location`, `Content-Disposition`, `Cache-Control`). `type='http'` MUST return the raw/HTML body with its declared `contentType` and headers; `type='json'` MUST return the existing `{result, generation, route, addon}` envelope with `application/json; charset=utf-8`. Responses MUST set `Cache-Control: no-store` for authenticated content and `Referrer-Policy: no-referrer` for token-bearing routes.

**JAC-ERR-001 — HTTP status and problem details.** Errors MUST use RFC 9457 Problem Details (`type`, `title`, `status`, `detail`, `instance`) with bounded plain text: `401` unauthenticated, `403` ACL/CSRF denial, `404` unknown route, `405` method not allowed, `413` oversized payload, `429` rate limited with `Retry-After`, `500` internal failure. `AccessError` MUST map to `403` and never leak hidden field names, SQL, stack traces or internal paths. A handler exception MUST NOT crash the HTTP worker.

**JAC-REQ-002 — request object completeness.** `AddonController.Request` SHOULD expose `env` (for authenticated routes), `sessionUid`, `headers`, `cookie(name)`, `param(name)`, `body`, `rawBody`, `remoteAddress`, `uri`, `csrfToken`, and helpers for `redirect` and `makeResponse` built on `AddonController.Result`. It MUST remain a pure-JDK value object; it MUST NOT embed the Odoo Python `request` object, a second session store, or a second ORM.

### 4.4 Routing, lifecycle and verification (P1)

**JAC-ROUTE-001 — deterministic precedence and conflict detection.** Route matching MUST use a deterministic specificity order: literal segments first, then `<int:id>` converters, then string converters, then module install sequence, then declaration order within the addon. Two routes with identical method set and equivalent pattern MUST be rejected at install/upgrade with an explicit error rather than silently shadowing each other.

**JAC-LIFE-001 — generation and database isolation.** Routes MUST remain visible only for installed addons, withdrawn on uninstall and pinned to the generation of the `Env` at dispatch. Route tables MUST NOT be shared across databases, and cached compiled patterns MUST be keyed by generation. Handoff Page routes (`docs/AGENT-HANDOFF-PAGE-SPEC.md`) remain a separate isolated Page Runtime and MUST NOT be registered as addon controller routes.

**JAC-VERIFY-001 — parity suite.** `features/http_controller.feature` + Java BDD MUST cover: path converters, method mismatch (405), declarative `$path`/`$query`/`$body` templates, code handler, `auth='none'` / `public` / `user` with non-superuser public principal, rejection of client-supplied `uid` on `auth='user'`, unauthenticated 401, ACL 403, CSRF rejection 403 on unsafe methods, `csrf=false` webhook path with signature verification, oversized body 413, conflicting route rejection, uninstall route withdrawal, generation pinning, and hostile input without panic. `./run-tests.sh` MUST pass with no external network call.

## 5. Compatibility and Non-Goals

- **Pure JDK and no crash**: no third-party web framework, no `unsafe`, no `panic`, no `unwrap`/`expect` in non-test code; all errors are `Result` or bounded exceptions.
- **No second HTTP server or ORM**: `AddonRouter` remains a projection onto `RpcServer` / `HttpServer` / `Env` / `AccessControl` / `SessionStore` (invariant 9, 22).
- **No Python runtime**: Odoo `@http.route` Python decorators, `request.httprequest`, Werkzeug objects and QWeb `website=True` rendering are **not** emulated. Portal-style pages are governed by `JAH-PORTAL-*` in `docs/AGENT-HANDOFF-PAGE-SPEC.md`; isolated agent pages use the separate Page Runtime (`JAH-RUN-002`).
- **Existing addons stay green**: `AiHandoffControllers` and `ProjectControllers` must continue to work; defaults for `csrf` and body limits must be introduced without breaking existing controller declarations, and any public-route privilege fix must be verified against existing tests.

## 6. Delivery Phases and Gates

| Phase | Deliverables | Gate |
| :--- | :--- | :--- |
| **P0 — Authentication and CSRF closure** | `JAC-AUTH-001..003`, `JAC-CSRF-001`, `JAC-REQ-001`; wire `RpcServer` authorized uid into `AddonRouter`; introduce restricted public user | `features/http_controller.feature` auth/CSRF scenarios + Java BDD; `./run-tests.sh` green |
| **P1 — Response, errors and routing** | `JAC-RESP-001`, `JAC-ERR-001`, `JAC-REQ-002`, `JAC-ROUTE-001`, `JAC-LIFE-001` | Full parity suite, hostile input and conflict tests; `./run-tests.sh` green |
| **P2 — Documentation and examples** | Addon controller authoring guide and reference example in `docs/ADDON-EXTENSION.md`; screenshot/API evidence if UI-facing | Full suite green; no regression in `ai` or `project` addons |

## 7. Open Decisions to Confirm

1. **Public user identity**: create a dedicated `base.public_user` (non-interactive, minimal ACL) versus requiring an explicitly configured public principal per database.
2. **CSRF default enforcement**: strict `csrf=true` for all `auth='user'` routes (recommended, may require updating existing callers) versus opt-in rollout behind a compatibility setting.
3. **Body size default**: a single global cap (for example 1 MiB) versus per-route override on `AddonController`.
4. **Route conflict policy**: reject ambiguous duplicates at install time (recommended) versus explicit `sequence` field on `@http.route`-equivalent declarations.
