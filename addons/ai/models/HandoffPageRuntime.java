package jodoo.addons.ai.models;

import jodoo.core.module.AddonController;
import jodoo.core.module.AddonPackage;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Isolated Page Runtime and Page API for Agent Handoff Pages per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-API-001, JAH-RUN-001,
 * JAH-RUN-002, JAH-LINK-001, JAH-CHAN-002). The host shell is a generic
 * static page that loads only same-origin runtime assets, isolates the
 * untrusted Page Document in a sandboxed frame without same-origin access and
 * exposes only the describe, call_kw, complete and revoke bridge methods.
 * Every response is non-cacheable, carries a restrictive Content Security
 * Policy, nosniff and a no-referrer policy, and errors use RFC 9457 Problem
 * Details with redacted request instances and no page metadata on denial.
 */
public final class HandoffPageRuntime {
    public static final String RUNTIME_JS_PATH = "/web/ai/handoff/runtime.js";
    public static final String RUNTIME_CSS_PATH = "/web/ai/handoff/runtime.css";
    public static final String SESSION_HEADER = "X-Jodoo-Page-Session";
    public static final String CSRF_HEADER = "X-Jodoo-CSRF";
    public static final String PAGE_SESSION_COOKIE = "__Host-jodoo_page_session";
    public static final int MAX_API_BODY_BYTES = 512 * 1024;
    public static final String HOST_CSP = "default-src 'none'; script-src 'self'; "
            + "style-src 'self'; connect-src 'self'; frame-src 'self'; frame-ancestors 'self'; "
            + "base-uri 'none'; form-action 'none'";
    public static final String DOCUMENT_CSP = "default-src 'none'; script-src 'unsafe-inline'; "
            + "style-src 'unsafe-inline'; img-src data:; connect-src 'none'; "
            + "frame-ancestors 'self'; base-uri 'none'; form-action 'none'";
    public static final String RECEIPT_CSP = "default-src 'none'; frame-ancestors 'self'; "
            + "base-uri 'none'; form-action 'none'";
    public static final String API_CSP = "default-src 'none'; frame-ancestors 'none'; "
            + "base-uri 'none'; form-action 'none'";
    private static final String HTML = "text/html; charset=utf-8";
    private static final String JSON = "application/json; charset=utf-8";
    private static final String PROBLEM = "application/problem+json; charset=utf-8";
    private static final String JS = "application/javascript; charset=utf-8";
    private static final String CSS = "text/css; charset=utf-8";
    private static final String PERMISSIONS_POLICY =
            "camera=(), microphone=(), geolocation=(), payment=(), usb=()";

    /** HTTP response produced by the Page Runtime and Page API. */
    public record Response(int status, String contentType, String body,
                           Map<String, String> headers) {}

    private static final class Denied extends RuntimeException {}
    private static final class PayloadTooLarge extends RuntimeException {}
    private static final class RateLimited extends RuntimeException {
        private final int retryAfter;
        RateLimited(int retryAfter) {
            this.retryAfter = retryAfter;
        }
        int retryAfter() { return retryAfter; }
    }
    private static final class BadRequest extends RuntimeException {
        BadRequest(String detail) { super(detail); }
    }
    private static final class Forbidden extends RuntimeException {
        Forbidden(String detail) { super(detail); }
    }

    private static final Map<Store, HandoffRateLimiter> LIMITERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private HandoffPageRuntime() {}

    /** Redacts the token path segment of a Page Runtime or Page API request path. */
    public static String redactPath(String path) {
        if (path == null) return "/";
        String[] parts = path.split("/", -1);
        if (parts.length >= 6 && "web".equals(parts[1]) && "ai".equals(parts[2])
                && "handoff".equals(parts[3]) && !parts[5].isEmpty())
            parts[5] = "<redacted>";
        return String.join("/", parts);
    }

    /** Serves the generic static runtime JavaScript or CSS asset. */
    public static Response asset(String name, AddonController.Request req) {
        String path = req.uri() == null ? "/web/ai/handoff/" + name : req.uri();
        if (!"GET".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "GET");
        return runtimeAsset(name);
    }

    /** Serves the generic static runtime JavaScript or CSS asset. */
    public static Response runtimeAsset(String name) {
        boolean js = "runtime.js".equals(name);
        try {
            String body = AddonPackage.text("ai", "static/handoff/" + name);
            return new Response(200, js ? JS : CSS, body, headers(HOST_CSP));
        } catch (RuntimeException e) {
            return notFound("/web/ai/handoff/" + name);
        }
    }

    /** Serves the host shell or the scriptless read-only receipt for a completed page. */
    public static Response shell(Env env, AddonController.Request req) {
        String path = uri(req);
        if (!"GET".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "GET");
        Instant now = Instant.now();
        int pageId = pageId(req);
        try {
            if (env == null) return internal(path);
            rateLimit(env, req, pageId, "page.open", now);
            Env root = env.sudo();
            String token = token(req);
            Map<String, Object> page = authorizePage(root, req, pageId, token, now, true,
                    "page.open");
            if ("completed".equals(str(page.get("state")))) {
                Env operator = operatorEnv(env, req, page, pageId, false, false, now);
                Map<String, Object> receipt = HandoffPageService.receipt(operator, pageId, now);
                return new Response(200, HTML, receiptHtml(receipt), headers(RECEIPT_CSP));
            }
            int operatorUid = intOf(page.get("operator_user_id"));
            int identityId = intOf(page.get("operator_identity_id"));
            boolean external = identityId > 0;
            String channel;
            if (external) {
                String incoming = sessionToken(req);
                if (incoming == null || incoming.isBlank()) {
                    HandoffPageService.denied(root, pageId, req.sessionUid(), "page.open",
                            "page session is required", now);
                    throw new Denied();
                }
                Map<String, Object> validated = HandoffPageSessionService.validateSession(root,
                        pageId, incoming, null, false, req.header("Origin"), expectedOrigin(req),
                        req.header("Sec-Fetch-Site"), now);
                channel = str(validated.get("channel"));
                if (channel == null || channel.isBlank()) throw new Denied();
            } else {
                if (req.sessionUid() <= 0 || req.sessionUid() != operatorUid) {
                    HandoffPageService.denied(root, pageId, req.sessionUid(), "page.open",
                            "operator mismatch", now);
                    throw new Denied();
                }
                channel = "web";
            }
            Env operator = env.withUser(operatorUid);
            HandoffPageSessionService.SessionGrant grant = external
                    ? HandoffPageSessionService.createSession(operator, pageId, channel,
                            identityId, now)
                    : HandoffPageSessionService.createBrowserSession(operator, pageId, now);
            return new Response(200, HTML, shellHtml(pageId, page, grant), headers(HOST_CSP));
        } catch (RateLimited e) {
            return rateLimited(env, req, pageId, "page.open", path, e.retryAfter(), now);
        } catch (HandoffPageSessionService.CsrfException e) {
            return forbidden(path);
        } catch (Denied e) {
            return notFound(path);
        } catch (Exception e) {
            return internal(path);
        }
    }

    /** Serves the stored self-contained Page Document to the bound operator. */
    public static Response document(Env env, AddonController.Request req) {
        String path = uri(req);
        if (!"GET".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "GET");
        Instant now = Instant.now();
        int pageId = pageId(req);
        try {
            if (env == null) return internal(path);
            rateLimit(env, req, pageId, "page.document", now);
            Env root = env.sudo();
            String token = token(req);
            Map<String, Object> page = authorizePage(root, req, pageId, token, now, false,
                    "page.document");
            operatorEnv(env, req, page, pageId, false, false, now);
            Map<String, Object> resolved = HandoffPageService.resolveVersion(root, page, pageId);
            String document = str(resolved.get("document"));
            if (document == null) throw new Denied();
            return new Response(200, HTML, document, headers(DOCUMENT_CSP));
        } catch (RateLimited e) {
            return rateLimited(env, req, pageId, "page.document", path, e.retryAfter(), now);
        } catch (Denied e) {
            return notFound(path);
        } catch (Exception e) {
            return internal(path);
        }
    }

    /** Returns page metadata, grant and result contract to the bound operator. */
    public static Response describe(Env env, AddonController.Request req) {
        String path = uri(req);
        if (!"GET".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "GET");
        Instant now = Instant.now();
        int pageId = pageId(req);
        try {
            if (env == null) return internal(path);
            rateLimit(env, req, pageId, "page.describe", now);
            Env root = env.sudo();
            String token = token(req);
            Map<String, Object> page = authorizePage(root, req, pageId, token, now, false,
                    "page.describe");
            Env operator = operatorEnv(env, req, page, pageId, true, false, now);
            return json(200, HandoffPageOperations.describe(operator, pageId, now));
        } catch (RateLimited e) {
            return rateLimited(env, req, pageId, "page.describe", path, e.retryAfter(), now);
        } catch (HandoffPageSessionService.CsrfException e) {
            return forbidden(path);
        } catch (Denied e) {
            return notFound(path);
        } catch (Forbidden e) {
            return forbidden(path, e.getMessage());
        } catch (BadRequest e) {
            return badRequest(path, e.getMessage());
        } catch (IllegalArgumentException e) {
            return operationFailure(path, e);
        } catch (Exception e) {
            return internal(path);
        }
    }

    /** Executes one Page Operation using the existing call_kw payload contract. */
    public static Response callKw(Env env, AddonController.Request req) {
        String path = uri(req);
        if (!"POST".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "POST");
        Instant now = Instant.now();
        int pageId = pageId(req);
        try {
            if (env == null) return internal(path);
            rateLimit(env, req, pageId, "page.call_kw", now);
            checkSize(req);
            Map<String, Object> body = parseObjectBody(req);
            Env root = env.sudo();
            String token = token(req);
            Map<String, Object> page = authorizePage(root, req, pageId, token, now, false,
                    "page.call_kw");
            Env operator = operatorEnv(env, req, page, pageId, true, true, now);
            Object result = executeCallKw(operator, pageId, body, now);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("result", result);
            out.put("generation", operator.reg.generation);
            return json(200, out);
        } catch (RateLimited e) {
            return rateLimited(env, req, pageId, "page.call_kw", path, e.retryAfter(), now);
        } catch (HandoffPageSessionService.CsrfException e) {
            return forbidden(path);
        } catch (PayloadTooLarge e) {
            return payloadTooLarge(path);
        } catch (Denied e) {
            return notFound(path);
        } catch (BadRequest e) {
            return badRequest(path, e.getMessage());
        } catch (Forbidden e) {
            return forbidden(path, e.getMessage());
        } catch (AccessError e) {
            return forbidden(path, safeDetail(e.getMessage(), "operation is not permitted"));
        } catch (IllegalArgumentException e) {
            return operationFailure(path, e);
        } catch (Exception e) {
            return internal(path);
        }
    }

    /** Records the validated completion result for the bound operator. */
    public static Response complete(Env env, AddonController.Request req) {
        String path = uri(req);
        if (!"POST".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "POST");
        Instant now = Instant.now();
        int pageId = pageId(req);
        try {
            if (env == null) return internal(path);
            rateLimit(env, req, pageId, "page.complete", now);
            checkSize(req);
            Map<String, Object> body = parseObjectBody(req);
            Env root = env.sudo();
            String token = token(req);
            Map<String, Object> page = authorizePage(root, req, pageId, token, now, false,
                    "page.complete");
            Env operator = operatorEnv(env, req, page, pageId, true, true, now);
            return json(200, HandoffPageOperations.complete(operator, pageId, body, now));
        } catch (RateLimited e) {
            return rateLimited(env, req, pageId, "page.complete", path, e.retryAfter(), now);
        } catch (HandoffPageSessionService.CsrfException e) {
            return forbidden(path);
        } catch (PayloadTooLarge e) {
            return payloadTooLarge(path);
        } catch (Denied e) {
            return notFound(path);
        } catch (BadRequest e) {
            return badRequest(path, e.getMessage());
        } catch (Forbidden e) {
            return forbidden(path, e.getMessage());
        } catch (IllegalArgumentException e) {
            return operationFailure(path, e);
        } catch (Exception e) {
            return internal(path);
        }
    }

    /** Operator self-revocation of the bound published page. */
    public static Response revoke(Env env, AddonController.Request req) {
        String path = uri(req);
        if (!"POST".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "POST");
        Instant now = Instant.now();
        int pageId = pageId(req);
        try {
            if (env == null) return internal(path);
            rateLimit(env, req, pageId, "page.revoke", now);
            checkSize(req);
            Map<String, Object> body = parseOptionalObjectBody(req);
            Env root = env.sudo();
            String token = token(req);
            Map<String, Object> page = authorizePage(root, req, pageId, token, now, false,
                    "page.revoke");
            Env operator = operatorEnv(env, req, page, pageId, true, true, now);
            HandoffPageOperations.revokeSelf(operator, pageId, str(body.get("reason")), now);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("page_id", pageId);
            out.put("state", "revoked");
            return json(200, out);
        } catch (RateLimited e) {
            return rateLimited(env, req, pageId, "page.revoke", path, e.retryAfter(), now);
        } catch (HandoffPageSessionService.CsrfException e) {
            return forbidden(path);
        } catch (PayloadTooLarge e) {
            return payloadTooLarge(path);
        } catch (Denied e) {
            return notFound(path);
        } catch (BadRequest e) {
            return badRequest(path, e.getMessage());
        } catch (Forbidden e) {
            return forbidden(path, e.getMessage());
        } catch (IllegalArgumentException e) {
            return operationFailure(path, e);
        } catch (Exception e) {
            return internal(path);
        }
    }

    /** Returns the immutable Read-only Receipt snapshot to the bound operator. */
    public static Response receipt(Env env, AddonController.Request req) {
        String path = uri(req);
        if (!"GET".equalsIgnoreCase(req.httpMethod())) return methodNotAllowed(path, "GET");
        Instant now = Instant.now();
        int pageId = pageId(req);
        try {
            if (env == null) return internal(path);
            rateLimit(env, req, pageId, "page.receipt", now);
            Env root = env.sudo();
            String token = token(req);
            Map<String, Object> page = authorizePage(root, req, pageId, token, now, true,
                    "page.receipt");
            Env operator = operatorEnv(env, req, page, pageId, true, false, now);
            return json(200, HandoffPageService.receipt(operator, pageId, now));
        } catch (RateLimited e) {
            return rateLimited(env, req, pageId, "page.receipt", path, e.retryAfter(), now);
        } catch (HandoffPageSessionService.CsrfException e) {
            return forbidden(path);
        } catch (Denied e) {
            return notFound(path);
        } catch (IllegalArgumentException e) {
            return operationFailure(path, e);
        } catch (Exception e) {
            return internal(path);
        }
    }

    // ---------- request authentication ----------

    private static Map<String, Object> authorizePage(Env root, AddonController.Request req,
                                                     int pageId, String token, Instant now,
                                                     boolean allowCompleted, String operation) {
        Map<String, Object> page;
        try {
            page = HandoffPageService.loadPage(root, pageId);
        } catch (IllegalArgumentException e) {
            throw new Denied();
        }
        String state = str(page.get("state"));
        if (!"published".equals(state) && !(allowCompleted && "completed".equals(state))) {
            HandoffPageService.denied(root, pageId, req.sessionUid(), operation,
                    "page is not available", now);
            throw new Denied();
        }
        if (!tokenValid(page, token, now)) {
            HandoffPageService.denied(root, pageId, req.sessionUid(), operation,
                    "page token is not valid", now);
            throw new Denied();
        }
        int operatorUid = intOf(page.get("operator_user_id"));
        int identityId = intOf(page.get("operator_identity_id"));
        try {
            HandoffPageService.validateOperator(root, operatorUid, identityId);
        } catch (IllegalArgumentException e) {
            HandoffPageService.denied(root, pageId, req.sessionUid(), operation,
                    "operator binding is unavailable", now);
            throw new Denied();
        }
        int retryAfter = limiter(root).check("identity:" + pageId,
                "operator:" + operatorUid + ":identity:" + identityId, now);
        if (retryAfter > 0) throw new RateLimited(retryAfter);
        return page;
    }

    private static Env operatorEnv(Env env, AddonController.Request req, Map<String, Object> page,
                                   int pageId, boolean requirePageSession, boolean stateChanging,
                                   Instant now) throws Exception {
        Env root = env.sudo();
        int operatorUid = intOf(page.get("operator_user_id"));
        int identityId = intOf(page.get("operator_identity_id"));
        boolean external = identityId > 0;
        if (!external && (req.sessionUid() <= 0 || req.sessionUid() != operatorUid)) {
            HandoffPageService.denied(root, pageId, req.sessionUid(), "page.access",
                    "operator mismatch", now);
            throw new Denied();
        }
        if (!requirePageSession) {
            if (external) {
                String incoming = sessionToken(req);
                if (incoming == null || incoming.isBlank()) {
                    HandoffPageService.denied(root, pageId, req.sessionUid(), "page.access",
                            "page session is required", now);
                    throw new Denied();
                }
                HandoffPageSessionService.validateSession(root, pageId, incoming, null, false,
                        req.header("Origin"), expectedOrigin(req), req.header("Sec-Fetch-Site"),
                        now);
            }
            return env.withUser(operatorUid);
        }
        String session = sessionToken(req);
        if (session == null || session.isBlank()) {
            HandoffPageService.denied(root, pageId, req.sessionUid(), "page.access",
                    "page session is required", now);
            throw new Denied();
        }
        HandoffPageSessionService.validateSession(root, pageId, session, req.header(CSRF_HEADER),
                stateChanging, req.header("Origin"), expectedOrigin(req),
                req.header("Sec-Fetch-Site"), now);
        return env.withUser(operatorUid);
    }

    private static boolean tokenValid(Map<String, Object> page, String token, Instant now) {
        if (token == null || token.isBlank()) return false;
        if (!HandoffSecrets.matches(token, str(page.get("token_hash")))) return false;
        Instant expires = HandoffPageSessionService.parseInstant(str(page.get("token_expires_at")));
        return expires != null && expires.isAfter(now);
    }

    private static String sessionToken(AddonController.Request req) {
        String header = req.header(SESSION_HEADER);
        if (header != null && !header.isBlank()) return header.trim();
        return cookieValue(req.header("Cookie"), PAGE_SESSION_COOKIE);
    }

    private static String cookieValue(String cookieHeader, String name) {
        if (cookieHeader == null || cookieHeader.isBlank()) return null;
        for (String part : cookieHeader.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            if (name.equals(part.substring(0, eq).trim()))
                return part.substring(eq + 1).trim();
        }
        return null;
    }

    private static String expectedOrigin(AddonController.Request req) {
        String host = req.header("Host");
        if (host == null || host.isBlank()) return null;
        String forwarded = req.header("X-Forwarded-Proto");
        String scheme = forwarded != null && forwarded.trim().equalsIgnoreCase("https")
                ? "https" : "http";
        return scheme + "://" + host.trim();
    }

    // ---------- rate limiting ----------

    private static HandoffRateLimiter limiter(Env env) {
        Store store = env.store;
        synchronized (LIMITERS) {
            HandoffRateLimiter limiter = LIMITERS.get(store);
            if (limiter == null) {
                HandoffLimits limits = HandoffLimits.defaults();
                limiter = new HandoffRateLimiter(limits.maxRequestsPerWindow(),
                        limits.rateLimitWindowSeconds());
                LIMITERS.put(store, limiter);
            }
            return limiter;
        }
    }

    private static void rateLimit(Env env, AddonController.Request req, int pageId,
                                  String operation, Instant now) {
        if (env == null) return;
        String token = token(req);
        String session = sessionToken(req);
        String cookie = req.header("Cookie");
        String credential;
        if (token != null && !token.isBlank()) credential = "token:" + token;
        else if (session != null && !session.isBlank()) credential = "session:" + session;
        else if (cookie != null && !cookie.isBlank()) credential = "cookie:" + cookie;
        else credential = "anonymous";
        String origin = req.remoteAddress() == null || req.remoteAddress().isBlank()
                ? "unknown" : req.remoteAddress();
        Map<String, String> buckets = new LinkedHashMap<>();
        buckets.put("credential", credential);
        if (session != null && !session.isBlank()) buckets.put("session", session);
        buckets.put("origin", origin);
        if (req.sessionUid() > 0)
            buckets.put("identity", "uid:" + req.sessionUid() + ":page:" + pageId);
        int retryAfter = limiter(env).checkAll(buckets, now);
        if (retryAfter > 0) throw new RateLimited(retryAfter);
    }

    private static Response rateLimited(Env env, AddonController.Request req, int pageId,
                                        String operation, String path, int retryAfter,
                                        Instant now) {
        if (env != null)
            HandoffPageService.denied(env.sudo(), pageId, req.sessionUid(), operation,
                    "rate limit exceeded", now);
        return problem(429, "Too Many Requests", "rate-limited", "rate limit exceeded", path,
                Map.of("Retry-After", String.valueOf(Math.max(1, retryAfter))));
    }

    // ---------- Page Operation call_kw ----------

    private static Object executeCallKw(Env operator, int pageId, Map<String, Object> req,
                                        Instant now) throws Exception {
        String model = str(req.get("model"));
        String method = str(req.get("method"));
        if (model == null || model.isBlank() || method == null || method.isBlank())
            throw new BadRequest("model and method are required");
        List<Object> args = req.get("args") instanceof List<?> list
                ? new ArrayList<>(list) : List.of();
        Map<String, Object> kwargs = req.get("kwargs") instanceof Map<?, ?> map
                ? Json.object(Json.stringify(map)) : Map.of();
        return switch (method) {
            case "search" -> HandoffPageOperations.search(operator, pageId, model,
                    domainArg(args, kwargs), orderArg(kwargs), limitArg(kwargs),
                    offsetArg(kwargs), now);
            case "search_count" -> HandoffPageOperations.searchCount(operator, pageId, model,
                    domainArg(args, kwargs), now);
            case "search_read" -> HandoffPageOperations.searchRead(operator, pageId, model,
                    domainArg(args, kwargs),
                    kwargs.containsKey("fields") ? strings(kwargs.get("fields"))
                            : (args.size() > 1 ? strings(args.get(1)) : List.of()),
                    orderArg(kwargs), limitArg(kwargs), offsetArg(kwargs), now);
            case "read" -> HandoffPageOperations.read(operator, pageId, model,
                    args.isEmpty() ? List.of() : ints(args.get(0)),
                    kwargs.containsKey("fields") ? strings(kwargs.get("fields"))
                            : (args.size() > 1 ? strings(args.get(1)) : List.of()), now);
            case "create" -> HandoffPageOperations.create(operator, pageId, model,
                    args.isEmpty() ? Map.of() : mapArg(args.get(0)), now);
            case "write" -> HandoffPageOperations.write(operator, pageId, model,
                    args.isEmpty() ? List.of() : ints(args.get(0)),
                    args.size() > 1 ? mapArg(args.get(1)) : Map.of(), now);
            case "unlink" -> HandoffPageOperations.unlink(operator, pageId, model,
                    args.isEmpty() ? List.of() : ints(args.get(0)), now);
            case "fields_get" -> HandoffPageOperations.fieldsGet(operator, pageId, model,
                    args.isEmpty() ? List.of() : strings(args.get(0)),
                    args.size() > 1 ? strings(args.get(1)) : null, now);
            case "read_group" -> HandoffPageOperations.readGroup(operator, pageId, model,
                    domainArg(args, kwargs),
                    args.size() > 1 ? strings(args.get(1))
                            : (kwargs.containsKey("groupby") ? strings(kwargs.get("groupby"))
                            : List.of()),
                    args.size() > 2 ? strings(args.get(2))
                            : (kwargs.containsKey("aggregates") ? strings(kwargs.get("aggregates"))
                            : List.of()),
                    orderArg(kwargs), limitArg(kwargs), offsetArg(kwargs), now);
            case "name_search" -> HandoffPageOperations.nameSearch(operator, pageId, model,
                    args.isEmpty() ? null : str(args.get(0)),
                    args.size() > 1 ? domainList(args.get(1)) : List.of(),
                    args.size() > 2 ? intOrNull(args.get(2)) : null,
                    args.size() > 3 ? str(args.get(3)) : str(kwargs.get("operator")), now);
            case "name_create" -> HandoffPageOperations.nameCreate(operator, pageId, model,
                    args.isEmpty() ? null : str(args.get(0)), now);
            case "default_get" -> HandoffPageOperations.defaultGet(operator, pageId, model,
                    args.isEmpty() ? List.of() : strings(args.get(0)), now);
            case "onchange" -> onchange(operator, pageId, model, args, now);
            default -> "ir.actions.server".equals(model) && "run".equals(method)
                    ? HandoffPageOperations.serverAction(operator, pageId,
                            serverActionIds(args, kwargs), serverActionContext(args, kwargs), now)
                    : invokeMethod(operator, pageId, model, method, args, kwargs, now);
        };
    }

    private static List<Integer> serverActionIds(List<Object> args, Map<String, Object> kwargs) {
        Object raw = args.isEmpty() ? kwargs.get("ids") : args.get(0);
        if (raw == null) return List.of();
        if (raw instanceof Number number) return List.of(number.intValue());
        if (raw instanceof List<?> list) return ints(list);
        throw new BadRequest("server action ids must be a list of integers");
    }

    private static Map<String, Object> serverActionContext(List<Object> args,
                                                           Map<String, Object> kwargs) {
        if (args.size() > 1 && args.get(1) instanceof Map<?, ?> map)
            return Json.object(Json.stringify(map));
        if (kwargs.get("context") instanceof Map<?, ?> map)
            return Json.object(Json.stringify(map));
        return Map.of();
    }

    private static Object onchange(Env operator, int pageId, String model, List<Object> args,
                                   Instant now) throws Exception {
        boolean canonical = args.size() >= 4
                || (args.size() >= 2 && isIdList(args.get(0)) && args.get(1) instanceof Map<?, ?>);
        List<Integer> ids = List.of();
        Map<String, Object> changes;
        List<String> fieldNames;
        Map<String, Object> spec;
        if (canonical) {
            ids = args.isEmpty() || args.get(0) == null ? List.of() : ints(args.get(0));
            changes = args.size() > 1 ? mapArg(args.get(1)) : Map.of();
            fieldNames = args.size() > 2 ? fieldNames(args.get(2)) : List.of();
            spec = args.size() > 3 ? mapArg(args.get(3)) : Map.of();
        } else {
            changes = args.isEmpty() ? Map.of() : mapArg(args.get(0));
            fieldNames = args.size() > 1 ? fieldNames(args.get(1)) : List.of();
            spec = args.size() > 2 ? mapArg(args.get(2)) : Map.of();
        }
        return HandoffPageOperations.onchange(operator, pageId, model, ids, changes, fieldNames,
                spec, now);
    }

    private static Object invokeMethod(Env operator, int pageId, String model, String method,
                                       List<Object> args, Map<String, Object> kwargs,
                                       Instant now) throws Exception {
        jodoo.core.meta.Model target = operator.reg.model(model);
        jodoo.core.meta.MethodKind kind = target == null
                ? jodoo.core.meta.MethodKind.UNDECLARED : target.methodKind(method);
        if (kind == jodoo.core.meta.MethodKind.MODEL)
            return HandoffPageOperations.invoke(operator, pageId, model, List.of(), method, args,
                    kwargs, now);
        List<Integer> ids = args.isEmpty() ? List.of() : ints(args.get(0));
        List<Object> methodArgs = args.size() > 1 ? args.subList(1, args.size()) : List.of();
        return HandoffPageOperations.invoke(operator, pageId, model, ids, method, methodArgs,
                kwargs, now);
    }

    private static List<Object> domainArg(List<Object> args, Map<String, Object> kwargs) {
        Object raw = kwargs.containsKey("domain") ? kwargs.get("domain")
                : (args.isEmpty() ? null : args.get(0));
        if (raw == null) return List.of();
        return domainList(raw);
    }

    private static List<Object> domainList(Object raw) {
        if (raw == null) return List.of();
        if (raw instanceof List<?> list) return new ArrayList<>(list);
        if (raw instanceof String text) {
            try {
                Object parsed = Json.parse(text);
                if (parsed instanceof List<?> list) return new ArrayList<>(list);
            } catch (RuntimeException e) {
                throw new BadRequest("domain must be a list");
            }
            throw new BadRequest("domain must be a list");
        }
        throw new BadRequest("domain must be a list");
    }

    private static String orderArg(Map<String, Object> kwargs) {
        return str(kwargs.get("order"));
    }

    private static Integer limitArg(Map<String, Object> kwargs) {
        return intOrNull(kwargs.get("limit"), "limit");
    }

    private static Integer offsetArg(Map<String, Object> kwargs) {
        return intOrNull(kwargs.get("offset"), "offset");
    }

    private static Integer intOrNull(Object raw) {
        return intOrNull(raw, "integer argument");
    }

    private static Integer intOrNull(Object raw, String label) {
        if (raw == null) return null;
        if (raw instanceof Number number) return number.intValue();
        throw new BadRequest(label + " must be an integer");
    }

    private static List<String> fieldNames(Object raw) {
        if (raw instanceof List<?> list) return strings(list);
        return List.of();
    }

    private static List<String> strings(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object value : list) out.add(String.valueOf(value));
        return out;
    }

    private static List<Integer> ints(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<Integer> out = new ArrayList<>();
        for (Object value : list) {
            if (value instanceof Number number) out.add(number.intValue());
            else throw new BadRequest("record ids must be integers");
        }
        return out;
    }

    private static boolean isIdList(Object raw) {
        if (!(raw instanceof List<?> list)) return false;
        for (Object value : list) if (!(value instanceof Number)) return false;
        return true;
    }

    private static Map<String, Object> mapArg(Object raw) {
        if (raw == null) return Map.of();
        if (raw instanceof Map<?, ?>) return Json.object(Json.stringify(raw));
        throw new BadRequest("expected an object argument");
    }

    // ---------- payload bounds and errors ----------

    private static void checkSize(AddonController.Request req) {
        String raw = req.rawBody();
        if (raw == null) return;
        if (raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_API_BODY_BYTES)
            throw new PayloadTooLarge();
    }

    private static Map<String, Object> parseObjectBody(AddonController.Request req) {
        String raw = req.rawBody();
        if (raw == null || raw.isBlank())
            throw new BadRequest("request payload is required");
        Object parsed;
        try {
            parsed = Json.parse(raw);
        } catch (RuntimeException e) {
            throw new BadRequest("request payload is not valid JSON");
        }
        if (!(parsed instanceof Map<?, ?>))
            throw new BadRequest("request payload must be a JSON object");
        return Json.object(raw);
    }

    private static Map<String, Object> parseOptionalObjectBody(AddonController.Request req) {
        String raw = req.rawBody();
        if (raw == null || raw.isBlank()) return Map.of();
        return parseObjectBody(req);
    }

    private static Response operationFailure(String path, IllegalArgumentException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (message.contains("handoff page is not available")) return notFound(path);
        if (message.contains("handoff page operation is not permitted")
                || message.contains("access denied"))
            return forbidden(path, "handoff page operation is not permitted");
        return badRequest(path, safeDetail(message, "handoff page operation failed"));
    }

    static String safeDetail(String message, String fallback) {
        if (message == null || message.isBlank()) return fallback;
        String cleaned = message.replaceAll("[\\r\\n\\t]+", " ").trim();
        cleaned = cleaned.replaceAll("[A-Za-z0-9_-]{32,}", "<redacted>");
        if (cleaned.length() > 256) cleaned = cleaned.substring(0, 256);
        return cleaned.isBlank() ? fallback : cleaned;
    }

    static Response json(int status, Object value) {
        return new Response(status, JSON, Json.stringify(value), headers(API_CSP));
    }

    static Response notFound(String path) {
        return problem(404, "Not Found", "not-found", "handoff page is not available", path, null);
    }

    private static Response forbidden(String path) {
        return forbidden(path, "request verification failed");
    }

    private static Response forbidden(String path, String detail) {
        return problem(403, "Forbidden", "forbidden", detail, path, null);
    }

    static Response badRequest(String path, String detail) {
        return problem(400, "Bad Request", "bad-request", detail, path, null);
    }

    static Response payloadTooLarge(String path) {
        return problem(413, "Payload Too Large", "payload-too-large",
                "request payload is too large", path, null);
    }

    static Response methodNotAllowed(String path, String allow) {
        return problem(405, "Method Not Allowed", "method-not-allowed",
                "method is not allowed", path, Map.of("Allow", allow));
    }

    static Response internal(String path) {
        return problem(500, "Internal Server Error", "internal",
                "the handoff page request could not be completed", path, null);
    }

    private static Response problem(int status, String title, String type, String detail,
                                    String path, Map<String, String> extraHeaders) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "urn:jodoo:problem:handoff/" + type);
        body.put("title", title);
        body.put("status", status);
        body.put("detail", detail);
        body.put("instance", redactPath(path));
        Map<String, String> out = headers(API_CSP);
        if (extraHeaders != null) out.putAll(extraHeaders);
        return new Response(status, PROBLEM, Json.stringify(body), out);
    }

    static Map<String, String> headers(String csp) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("Content-Security-Policy", csp);
        out.put("Referrer-Policy", "no-referrer");
        out.put("X-Content-Type-Options", "nosniff");
        out.put("Cache-Control", "no-store");
        out.put("Permissions-Policy", PERMISSIONS_POLICY);
        return out;
    }

    // ---------- HTML rendering ----------

    static String shellHtml(int pageId, Map<String, Object> page,
                            HandoffPageSessionService.SessionGrant grant) {
        return shellHtml(pageId, page, grant, null);
    }

    static String shellHtml(int pageId, Map<String, Object> page,
                            HandoffPageSessionService.SessionGrant grant, String basePath) {
        Map<String, Object> boot = new LinkedHashMap<>();
        boot.put("page_id", pageId);
        boot.put("session_token", grant.sessionToken());
        boot.put("csrf_token", grant.csrfToken());
        if (basePath != null) boot.put("base_path", basePath);
        String bootJson = Json.stringify(boot).replace("<", "\\u003c")
                .replace(">", "\\u003e").replace("&", "\\u0026");
        String name = str(page.get("name"));
        StringBuilder out = new StringBuilder();
        out.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">");
        out.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">");
        out.append("<meta name=\"referrer\" content=\"no-referrer\">");
        out.append("<title>").append(esc(name == null ? "Handoff Page" : name)).append("</title>");
        out.append("<link rel=\"stylesheet\" href=\"").append(RUNTIME_CSS_PATH).append("\">");
        out.append("<script type=\"application/json\" id=\"jodoo-handoff-boot\">")
                .append(bootJson).append("</script>");
        out.append("<script src=\"").append(RUNTIME_JS_PATH).append("\" defer></script>");
        out.append("</head><body data-page-id=\"").append(pageId)
                .append("\" data-state=\"published\"><main class=\"jodoo-handoff-host\">");
        out.append("<p id=\"jodoo-handoff-status\" role=\"status\">Loading handoff page...</p>");
        out.append("<iframe id=\"jodoo-handoff-frame\" class=\"jodoo-handoff-frame\" "
                + "title=\"Handoff Page\" sandbox=\"allow-scripts\" "
                + "referrerpolicy=\"no-referrer\"></iframe>");
        out.append("</main></body></html>");
        return out.toString();
    }

    private static String receiptHtml(Map<String, Object> receipt) {
        String name = str(receipt.get("name"));
        String decision = str(receipt.get("result_decision"));
        String version = str(receipt.get("version"));
        String completedAt = str(receipt.get("completed_at"));
        String result = receipt.get("result") == null ? ""
                : Json.stringify(receipt.get("result"));
        StringBuilder out = new StringBuilder();
        out.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">");
        out.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">");
        out.append("<title>Handoff Receipt</title></head><body data-state=\"completed\">");
        out.append("<main id=\"jodoo-handoff-receipt\"><h1>Completed</h1>");
        out.append("<p class=\"handoff-name\">").append(esc(name)).append("</p><dl>");
        out.append("<dt>Version</dt><dd>").append(esc(version)).append("</dd>");
        if (decision != null)
            out.append("<dt>Decision</dt><dd>").append(esc(decision)).append("</dd>");
        if (completedAt != null)
            out.append("<dt>Completed at</dt><dd>").append(esc(completedAt)).append("</dd>");
        out.append("</dl><h2>Result</h2><pre>").append(esc(result)).append("</pre>");
        out.append("</main></body></html>");
        return out.toString();
    }

    private static String esc(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    // ---------- request helpers ----------

    static String uri(AddonController.Request req) {
        String uri = req.uri();
        if (uri != null && !uri.isBlank()) return uri;
        return "/web/ai/handoff/" + pageId(req) + "/" + (token(req) == null ? "" : token(req));
    }

    static int pageId(AddonController.Request req) {
        Object raw = req.path() == null ? null : req.path().get("page_id");
        if (raw instanceof Number number) return number.intValue();
        try {
            return raw == null ? 0 : Integer.parseInt(String.valueOf(raw));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String token(AddonController.Request req) {
        Object raw = req.path() == null ? null : req.path().get("token");
        return raw == null ? null : String.valueOf(raw);
    }

    static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    static int intOf(Object raw) {
        if (raw instanceof Number number) return number.intValue();
        try {
            return raw == null ? 0 : Integer.parseInt(String.valueOf(raw));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
