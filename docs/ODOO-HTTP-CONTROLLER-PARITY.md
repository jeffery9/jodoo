# Odoo `http.Controller` Parity Specification for jodoo

**Status**: Implemented — Odoo-compatible API (P1a), strict P0 authentication/CSRF, materialized `base.public_user` with minimal ACL, and P1b error/routing gates.
**Scope**: Achieving an API-compatible Odoo `@http.route` / `http.Controller` / `request` / `Response` contract in jodoo, built on the existing `AddonController` / `AddonRouter` / `RpcServer` dispatch. The goal is identical API names, parameter defaults and request/response semantics wherever the pure-JDK Java runtime allows, with explicit language-boundary differences documented.
**Related documents**: `docs/WEB-CLIENT-SPEC.md` (`JWC-*`), `docs/ADDON-EXTENSION.md`, `docs/AGENT-HANDOFF-PAGE-SPEC.md` (isolated Page Runtime), `docs/OUTBOUND-EMAIL-IDENTITY.md`, `AGENTS.md` invariants 9 and 22, `features/server_worker.feature`.

## 1. Conclusion and Scope of Equivalence

**jodoo already has an Odoo-style controller layer**; it is not a from-scratch feature. `src/jodoo/core/module/AddonController.java` is explicitly documented as "analogous to `@http.route` on an `http.Controller`". Addons declare routes, the router resolves path parameters and generation-scoped visibility, and dispatch runs on the caller's `Env`.

The user-directed target is **the same API**, not merely equivalent behaviour. Therefore this specification adds an Odoo-named Java API surface (`@http.route` equivalent annotation, `http.Controller`, `request`, `Response`) that compiles down to the existing `AddonController` records, so there is one dispatch path, one lifecycle and one security gate. Python syntax cannot be reproduced in a pure-JDK application; §3 documents the exact naming and semantic parity and the unavoidable Java syntax differences.

The two authentication gaps identified in the initial audit are closed in the strict `RpcServer` path:

1. `AddonRouter` uses a non-superuser `publicUid` (`Env.PUBLIC_UID = 4`, rejected for interactive login) instead of `Env.SUPERUSER_ID` for `auth='public'`; on the first strict public-route dispatch, `PublicUserService.ensure` materializes `base.public_user` (xmlid, `res.users` row at uid 4, `base.public_partner`, `base.group_public`) and read-only `ir.model.access` grants for `base.group_public`, so ACL is enforced for that principal.
2. `RpcServer.dispatchController` authorizes `auth='user'` routes from the session or R42 bearer token before dispatching, passes the derived `sessionUid` into `AddonRouter.dispatch`, and `AddonRouter.callerUid` in strict mode ignores client-supplied `uid`. Unsafe `auth='user'` routes validate the session-bound CSRF token plus `Origin` / `Sec-Fetch-Site`.

Non-strict direct `AddonRouter` construction (used by legacy in-process callers) preserves its previous error shape and compatibility behaviour. Provisioning is lazy on the first strict public-route dispatch so databases that never serve public routes keep their existing record sequences.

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

## 3. Odoo-Compatible API Surface

The public API MUST use Odoo's names, defaults and semantics, expressed as Java on top of the existing `AddonController` records:

```java
package jodoo.core.http;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface route {
    String value() default "/";          // Odoo: route='/'
    String type() default "http";        // Odoo: type='http' | 'json'
    String auth() default "user";        // Odoo: auth='user' | 'public' | 'none'
    String[] methods() default {"GET"};  // Odoo: methods=['GET']
    boolean csrf() default true;         // Odoo: csrf=True (http, auth='user')
    boolean website() default false;     // Odoo: website=False (reserved, see §7)
    boolean static_route() default false;// Odoo: static=False (reserved)
}
```

```java
package jodoo.core.http;

/** Equivalent of Odoo's http.Controller base class. */
public abstract class Controller {
    protected static request request() { return jodoo.core.http.request.current(); }
}

/** Odoo-style request facade: request.env, request.params, request.httprequest, request.session. */
public final class request {
    public static request current();
    public Env env();                       // caller Env, no sudo
    public int uid();
    public Session session();               // uid, db, session_id, authenticate(), logout()
    public Map<String, Object> params();    // merged path + query + body
    public HttpRequest httprequest();       // method, path, args, values, form, headers, cookies, remote_addr
    public String csrf_token();
    public Response make_response(Object data, List<String[]> headers,
                                  Integer status, String mimetype);
    public Response make_json_response(Object data, Integer status);
    public Response redirect(String location, int code);
}

/** Odoo-style Response facade, convertible to AddonController.Result. */
public final class Response {
    public Response(Object data, List<String[]> headers, int status, String mimetype);
    public Response set_cookie(String key, String value, Map<String, Object> options);
    public Response delete_cookie(String key, Map<String, Object> options);
    public Response set_header(String key, String value);
    public AddonController.Result toResult();
}
```

**Symbol mapping**

| Odoo symbol / parameter | jodoo API | Parity rule |
| :--- | :--- | :--- |
| `@http.route(route=..., type=..., auth=..., methods=..., csrf=..., website=...)` | `@jodoo.core.http.route` with identical member names and defaults | Declarative JSON routes also accept the identical keys |
| `class MyController(http.Controller)` | `class MyController extends jodoo.core.http.Controller` | Discovered via `AddonCode.controllers()` / annotation scan of declared `code` classes |
| `request.env` | `request.current().env()` | Caller `Env`, same generation, ACL and company scope; no `sudo` |
| `request.uid`, `request.session` | `request.uid()`, `request.session()` | Server-derived uid only (`JAC-AUTH-001`); session facade over `SessionStore` |
| `request.params`, `request.httprequest` | `request.params()`, `request.httprequest()` | Merged path/query/body plus method/headers/cookies/remote address |
| `request.csrf_token()` | `request.csrf_token()` | Session-bound synchronizer token (`JAC-CSRF-001`) |
| `request.make_response(...)`, `request.redirect(...)`, `request.make_json_response(...)` | Same method names on `request` | Returns `Response`, mapped to `AddonController.Result` |
| `Response` / `werkzeug.wrappers.Response` | `jodoo.core.http.Response` | `status`, `headers`, `mimetype`, `data`, `set_cookie`, `delete_cookie`, `location` |
| `def index(self, id, **kwargs)` parameter injection | `params().get("id")` or `@RouteParam("id")` typed binding | Java has no `**kwargs`; explicit typed binding is the Java equivalent |
| `request.render(xmlid, values)` | Deferred | Server-side QWeb portal rendering is outside scope (`JAH-PORTAL-*`); isolated agent pages use `JAH-RUN-002` |

**Language boundary**: annotations replace Python decorators, Java method signatures are statically typed, and no `safe_eval` or Python runtime is introduced. Beyond syntax, the API names, defaults and security semantics match Odoo so an addon author familiar with `@http.route` can map directly without learning a parallel design.

**JAC-API-001 — route annotation and declarative key parity (implemented).** `@jodoo.core.http.route` exposes `value`/`route`, `type`, `auth`, `methods`, `csrf`, `website`, `static_route` with Odoo's defaults. Declarative controller JSON accepts the same Odoo key names (`route`, `type`, `auth`, `methods`, `csrf`, `website`, `static`) in addition to existing jodoo fields. Unknown keys and reserved `website=true` / `static=true` are rejected.

**JAC-API-002 — Controller base class and single dispatch path (implemented).** `jodoo.core.http.Controller` and annotated methods are discovered through `AddonCode.controllerClasses()` and compiled by `ControllerRegistry` into `AddonController` records at generation build time. `AddonRouter` remains the single dispatch authority; no second router or request-time reflection scan exists. Supported method signatures are zero-arg (using `request()`) or one `AddonController.Request` parameter.

**JAC-API-003 — request facade lifecycle (implemented).** `request.current()` is bound to the active `AddonController.Request`, `Env` and validated CSRF token for the duration of one handler call on the executing thread and is restored/cleared in a `finally` block so pooled HTTP and worker threads never leak identity or session state. Calling `request.current()` outside a controller dispatch throws `IllegalStateException`. `request.configureSessionHost(store, authenticator)` wires `request.session()` to `SessionStore` and the host credential verifier.

**JAC-API-004 — Response conversion and compatibility (implemented).** `Response.toResult()` produces `AddonController.Result` with all headers, status, `mimetype`, binary `raw` data and multiple `Set-Cookie` values preserved; `RpcServer.Reply` propagates cookies and raw bytes unchanged to `HttpExchange` (including `Set-Cookie` via `add`). Existing `AddonController.Handler` implementations returning `AddonController.Result` or a plain value remain valid.

## 4. Feature Parity Matrix

| Odoo `http.Controller` / `@http.route` | jodoo equivalent today | Status |
| :--- | :--- | :--- |
| `@http.route` annotation names and defaults | `@jodoo.core.http.route` + identical JSON keys | Implemented (Java requires `value = "/path"` when combined with other members) |
| `http.Controller` base class | `jodoo.core.http.Controller` | Implemented |
| `request` and `Response` API | `jodoo.core.http.request` / `Response` facades | Implemented |
| Route declaration with `<int:id>` / `<string>` converters | `AddonController` route `SEGMENT` (`<int:id>`, `<name>`, `{name}`) | Implemented |
| `methods=['GET','POST']` | `methods`, 405 on mismatch | Implemented |
| `type='json'` / `type='http'` | `type`, `content_type`, `Result` with raw bytes and cookie helpers | Implemented |
| `auth='none' | 'public' | 'user'` | Same three strings on `AddonController`, strict `RpcServer` derives uid and materializes `base.public_user` / `base.group_public` with minimal read-only ACL | Implemented (strict path) |
| `csrf=True|False` | `csrf` on `@route` / `AddonController`; session-bound token, `Origin` and `Sec-Fetch-Site` checks on unsafe `auth='user'` routes | Implemented |
| `request` object (env, params, session, cookies, headers, csrf_token) | `jodoo.core.http.request` + `HttpRequest` / `Session` facades over `AddonController.Request` | Implemented |
| `request.make_response`, `request.redirect`, `Response` with headers/cookies/status | `jodoo.core.http.Response` with `set_cookie`, `delete_cookie`, `set_header`, `toResult()` | Implemented |
| Addon/lifecycle-scoped route registration | `AddonPackage.controllers` over installed addons + generation pinning | Implemented |
| `website=True`, QWeb template rendering | Not present; `docs/WEB-ADDON.md` §699 notes portal-style server QWeb as a separate concern | Out of scope (see `JAH-PORTAL-*` in `docs/AGENT-HANDOFF-PAGE-SPEC.md`) |
| Error handling (401/403/404/405/413/429/500, Problem Details) | RFC 9457 Problem Details in strict `RpcServer` / `AddonRouter`; bounded 1 MiB body and duplicate-query rejection | Implemented (strict path; 429 owned by Handoff/token limiters) |
| Route specificity and conflict detection | Deterministic specificity sort + `AddonRouter.checkConflicts` | Implemented |
| Session / bearer token authentication | `RpcServer` `SessionStore` + `ApiTokenService` (R42) + `TokenRateLimiter` wired into `dispatchController` | Implemented |

## 5. Normative Gap Requirements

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

**JAC-VERIFY-001 — parity suite.** `features/http_controller.feature` + `HttpControllerBddTest` cover the `@route` / `Controller` / `request` / `Response` API and `finally` cleanup, declarative Odoo key parity, invalid route rejection, status/headers/cookies, JSON and redirect responses, strict `auth='user'` / `auth='public'` enforcement, CSRF, bounded request parsing, RFC 9457 Problem Details and deterministic route conflict detection (11 scenarios). `./run-tests.sh` MUST pass with no external network call.

## 6. Compatibility and Non-Goals

- **Pure JDK and no crash**: no third-party web framework, no `unsafe`, no `panic`, no `unwrap`/`expect` in non-test code; all errors are `Result` or bounded exceptions.
- **No second HTTP server or ORM**: `AddonRouter` remains a projection onto `RpcServer` / `HttpServer` / `Env` / `AccessControl` / `SessionStore` (invariant 9, 22).
- **No Python runtime**: Odoo `@http.route` Python decorators, `request.httprequest`, Werkzeug objects and QWeb `website=True` rendering are **not** emulated. Portal-style pages are governed by `JAH-PORTAL-*` in `docs/AGENT-HANDOFF-PAGE-SPEC.md`; isolated agent pages use the separate Page Runtime (`JAH-RUN-002`).
- **Existing addons stay green**: `AiHandoffControllers` and `ProjectControllers` must continue to work; defaults for `csrf` and body limits must be introduced without breaking existing controller declarations, and any public-route privilege fix must be verified against existing tests.

## 7. Delivery Phases and Gates

| Phase | Deliverables | Gate |
| :--- | :--- | :--- |
| **P0 — Authentication and CSRF closure** (implemented) | `JAC-AUTH-001..003`, `JAC-CSRF-001`, `JAC-REQ-001`; strict `RpcServer` authorized uid into `AddonRouter`, materialized `base.public_user` + minimal ACL, session CSRF, 1 MiB body cap | `features/http_controller.feature` auth/CSRF scenarios + Java BDD; `./run-tests.sh` green (1229 Java / 257 JS) |
| **P1a — Odoo-compatible API** (implemented) | `JAC-API-001..004`, `JAC-RESP-001` raw/cookies, declarative Odoo keys, `ControllerRegistry` | `features/http_controller.feature` + `HttpControllerBddTest`; `./run-tests.sh` green |
| **P1b — Errors, request completeness and routing** (implemented) | `JAC-ERR-001`, `JAC-REQ-002`, `JAC-ROUTE-001`, `JAC-LIFE-001`; RFC 9457 problem details, specificity sort, conflict detection | Full parity suite, hostile input and conflict tests; `./run-tests.sh` green |
| **P2 — Documentation and examples** | Addon controller authoring guide and reference example in `docs/ADDON-EXTENSION.md`; screenshot/API evidence if UI-facing | Full suite green; no regression in `ai` or `project` addons |

## 8. Decisions

1. **Public user identity**: resolved — `base.public_user` is materialized on first strict public-route dispatch as a `res.users` row at the reserved non-interactive `Env.PUBLIC_UID = 4` (login `public`, no password, `base.group_public`), with xmlids `base.public_user`, `base.public_partner`, `base.group_public` and read-only `ir.model.access` grants for `base.group_public`. Follow-up: expose the public model allowlist as configurable base data if deployments need broader public read access.
2. **CSRF default enforcement**: resolved — strict `csrf=true` for unsafe `auth='user'` routes; existing `auth='public'` addon routes that verify their own tokens (for example `AiHandoffControllers`) keep their own CSRF mechanism.
3. **Body size default**: resolved for this phase to a single 1 MiB cap in strict `RpcServer` (`AddonRouter` constructor parameter); per-route override remains a follow-up.
4. **Route conflict policy**: resolved — deterministic specificity order with `AddonRouter.checkConflicts` rejecting ambiguous duplicates.
5. **Java annotation casing**: resolved — lowercase `@route` / `@Controller` / `request` to mirror Odoo names exactly.
