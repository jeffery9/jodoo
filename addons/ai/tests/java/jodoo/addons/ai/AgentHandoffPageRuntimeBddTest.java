package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffDeliveryService.Redemption;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageRuntime;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffPageSessionService;
import jodoo.addons.ai.models.HandoffPageSessionService.SessionGrant;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.http.SessionStore;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_runtime.feature. */
public class AgentHandoffPageRuntimeBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\",\"search\",\"search_read\",\"create\"],"
            + "\"fields\":[\"name\"]}]}";

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules, Env env,
                           RpcServer server, SessionStore sessions, int companyUid, int adminUid,
                           int operatorUid, int otherUid, int groupUid) {}

    private record Shell(String path, String cookie, String sessionToken, String csrfToken,
                         String html) {}

    private static Fixture setup() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("ai");
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        Env env = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(group));
        int operator = BddSupport.resUser(env, "operator", "Operator", company, List.of(group));
        int other = BddSupport.resUser(env, "other", "Other", company, List.of(group));
        for (String model : List.of("res.partner", "res.users", AiHandoffDefs.PAGE,
                AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT, AiHandoffDefs.EXTERNAL_IDENTITY,
                AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE, AiHandoffDefs.DELIVERY,
                AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        SessionStore sessions = new SessionStore(600_000, false);
        RpcServer server = new RpcServer(manager, memory, modules, true, true, true)
                .withAuth(sessions, "user");
        return new Fixture(manager, memory, modules, env, server, sessions, company, admin,
                operator, other, group);
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id")))
            return intOf(row.get("id"));
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static Env operatorEnv(Fixture f) {
        return new Env(f.manager().current(), f.memory(), f.operatorUid(), new AclService());
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1>"
                + "<script>window.addEventListener('message',function(e){"
                + "if(e.source!==window.parent)return;});</script></body></html>";
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static int intOf(Object raw) {
        return raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw));
    }

    private static String cookieFor(Fixture f, int uid) {
        SessionStore.Session session = f.sessions().create(uid, Map.of("uid", uid));
        return "session_id=" + session.id();
    }

    private static Map<String, String> headers(String sessionToken, String csrfToken,
                                               String origin, String secFetchSite) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("Host", "localhost:8069");
        out.put("Origin", origin == null ? "http://localhost:8069" : origin);
        out.put("Sec-Fetch-Site", secFetchSite == null ? "same-origin" : secFetchSite);
        if (sessionToken != null) out.put(HandoffPageRuntime.SESSION_HEADER, sessionToken);
        if (csrfToken != null) out.put(HandoffPageRuntime.CSRF_HEADER, csrfToken);
        return out;
    }

    private static Map<String, String> headers(String sessionToken, String csrfToken) {
        return headers(sessionToken, csrfToken, null, null);
    }

    private static int publishedPage(Fixture f, String name, int identityId, Instant now)
            throws Exception {
        PageInput input = new PageInput(name, f.operatorUid(), identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("RUNTIME-MARKER"), null, GRANT,
                APPROVAL_CONTRACT, now.plusSeconds(3600).toString());
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), now);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), now.plusSeconds(1));
        return id;
    }

    private static int identity(Fixture f, String subject, Instant now) throws Exception {
        return f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "chatbox", "tenant", "app-1", "subject", subject,
                "operator_user_id", f.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", now.toString(), "active", true));
    }

    private static String tokenFor(Fixture f, int pageId, String channel, Instant now)
            throws Exception {
        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), pageId, channel, List.of("url"), "idem-" + pageId + "-" + channel, now);
        Redemption redeemed = HandoffDeliveryService.redeemDelivery(operatorEnv(f), pageId,
                String.valueOf(descriptor.get("delivery_ref")), "url", channel,
                now.plusSeconds(2));
        return redeemed.pageToken();
    }

    private static String pathOf(int pageId, String token) {
        return "/web/ai/handoff/" + pageId + "/" + token;
    }

    private static Map<String, Object> bootOf(String html) {
        Matcher matcher = Pattern.compile(
                "<script type=\"application/json\" id=\"jodoo-handoff-boot\">(.*?)</script>",
                Pattern.DOTALL).matcher(html);
        isTrue(matcher.find(), "missing boot data element");
        return Json.object(matcher.group(1));
    }

    private static RpcServer.Reply get(Fixture f, String path, String cookie,
                                       Map<String, String> headers) {
        return f.server().handleWeb("GET", path, null, null, cookie, headers);
    }

    private static RpcServer.Reply post(Fixture f, String path, String body, String cookie,
                                        Map<String, String> headers) {
        return f.server().handleWeb("POST", path, null, body, cookie, headers);
    }

    private static Shell openShell(Fixture f, int pageId, String token) {
        String path = pathOf(pageId, token);
        String cookie = cookieFor(f, f.operatorUid());
        RpcServer.Reply reply = get(f, path, cookie, headers(null, null));
        eq(reply.status(), 200);
        Map<String, Object> boot = bootOf(reply.json());
        return new Shell(path, cookie, str(boot.get("session_token")),
                str(boot.get("csrf_token")), reply.json());
    }

    private static List<Map<String, Object>> audits(Fixture f, int pageId) {
        List<Integer> ids = f.env().search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return f.env().read(AiHandoffDefs.AUDIT, ids,
                List.of("event_type", "outcome", "reason", "data_json"));
    }

    private static long auditCount(Fixture f, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : audits(f, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static Map<String, Object> problem(RpcServer.Reply reply) {
        isTrue(reply.contentType().startsWith("application/problem+json"),
                "expected problem+json, got " + reply.contentType());
        Map<String, Object> out = Json.object(reply.json());
        isTrue(out.get("type") instanceof String && !String.valueOf(out.get("type")).isBlank(),
                "missing type");
        isTrue(out.get("title") instanceof String && !String.valueOf(out.get("title")).isBlank(),
                "missing title");
        eq(((Number) out.get("status")).intValue(), reply.status());
        isTrue(out.get("detail") instanceof String && !String.valueOf(out.get("detail")).isBlank(),
                "missing detail");
        isTrue(out.get("instance") instanceof String && !String.valueOf(out.get("instance")).isBlank(),
                "missing instance");
        isFalse(reply.json().contains("Exception"), "problem must not carry stack traces");
        isFalse(reply.json().contains("at jodoo."), "problem must not carry stack frames");
        assertNoCacheHeaders(reply);
        return out;
    }

    private static void assertNoCacheHeaders(RpcServer.Reply reply) {
        eq("no-store", reply.headers().get("Cache-Control"));
        eq("nosniff", reply.headers().get("X-Content-Type-Options"));
        eq("no-referrer", reply.headers().get("Referrer-Policy"));
        isTrue(reply.headers().get("Content-Security-Policy") != null, "missing CSP");
    }

    private static void assertNoPageMetadata(String text, String name, String token) {
        isFalse(text.contains(name), "page name leaked: " + text);
        isFalse(text.contains("RUNTIME-MARKER"), "document content leaked");
        isFalse(text.contains("Operator"), "operator identity leaked");
        isFalse(text.contains(token), "page token leaked");
    }

    @Test("Given a published handoff page for the bound internal operator with a valid page token and jodoo session; when the operator requests the Page Runtime host shell, the page document and the static runtime assets; then the shell is a minimal standalone HTML page loading only same-origin runtime assets with a sandboxed allow-scripts iframe and no webclient bundle, strict CSP, Referrer-Policy no-referrer, nosniff and no-store headers, the document route serves the stored self-contained HTML with its own restrictive CSP blocking external origins and network access, and the shell HTML carries no page token or document content while the boot data holds only the page id and one-time session and CSRF tokens")
    public void hostShellDocumentAndRuntimeCarryStrictIsolationHeaders() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int pageId = publishedPage(f, "Runtime shell page", 0, now);
        String token = tokenFor(f, pageId, "web", now);
        String cookie = cookieFor(f, f.operatorUid());
        String path = pathOf(pageId, token);

        RpcServer.Reply shell = get(f, path, cookie, headers(null, null));
        eq(shell.status(), 200);
        eq(shell.contentType(), "text/html; charset=utf-8");
        assertNoCacheHeaders(shell);
        String csp = shell.headers().get("Content-Security-Policy");
        for (String directive : List.of("default-src 'none'", "script-src 'self'",
                "style-src 'self'", "connect-src 'self'", "frame-src 'self'",
                "frame-ancestors 'self'", "base-uri 'none'", "form-action 'none'"))
            isTrue(csp.contains(directive), "host shell CSP missing " + directive + ": " + csp);
        isTrue(shell.headers().containsKey("Permissions-Policy"), "missing Permissions-Policy");
        String html = shell.json();
        isTrue(html.contains("<iframe"), "host shell must embed the sandboxed frame");
        isTrue(html.contains("sandbox=\"allow-scripts\""), "sandbox must be allow-scripts");
        for (String forbidden : List.of("allow-same-origin", "allow-top-navigation",
                "allow-popups", "allow-forms"))
            isFalse(html.contains(forbidden), "sandbox must not grant " + forbidden);
        isTrue(html.contains("/web/ai/handoff/runtime.js"), "missing same-origin runtime script");
        isTrue(html.contains("/web/ai/handoff/runtime.css"), "missing same-origin runtime style");
        for (String forbidden : List.of("/web/app.js", "/web/assets/", "web.assets",
                "<script>", "RUNTIME-MARKER", token))
            isFalse(html.contains(forbidden), "shell must not include " + forbidden);
        Map<String, Object> boot = bootOf(html);
        eq(intOf(boot.get("page_id")), pageId);
        isTrue(str(boot.get("session_token")) != null
                && str(boot.get("session_token")).length() >= 32, "missing boot session token");
        isTrue(str(boot.get("csrf_token")) != null
                && str(boot.get("csrf_token")).length() >= 32, "missing boot CSRF token");
        isFalse(boot.containsKey("token"), "boot must not carry the page token");
        isFalse(boot.containsKey("document"), "boot must not carry the page document");

        RpcServer.Reply document = get(f, path + "/document", cookie, headers(null, null));
        eq(document.status(), 200);
        eq(document.contentType(), "text/html; charset=utf-8");
        assertNoCacheHeaders(document);
        String documentCsp = document.headers().get("Content-Security-Policy");
        for (String directive : List.of("default-src 'none'", "script-src 'unsafe-inline'",
                "style-src 'unsafe-inline'", "connect-src 'none'", "frame-ancestors 'self'",
                "base-uri 'none'", "form-action 'none'"))
            isTrue(documentCsp.contains(directive),
                    "document CSP missing " + directive + ": " + documentCsp);
        String documentCspWithoutFrameAncestors = documentCsp.replace("frame-ancestors 'self'", "");
        isFalse(documentCspWithoutFrameAncestors.contains("'self'"),
                "document CSP must not allow same-origin loads: " + documentCsp);
        isTrue(document.json().contains("RUNTIME-MARKER"), "document body missing");

        RpcServer.Reply js = get(f, HandoffPageRuntime.RUNTIME_JS_PATH, null, headers(null, null));
        eq(js.status(), 200);
        isTrue(js.contentType().startsWith("application/javascript"), js.contentType());
        assertNoCacheHeaders(js);
        isTrue(js.json().contains("MessageChannel"), "runtime must use MessageChannel");
        RpcServer.Reply css = get(f, HandoffPageRuntime.RUNTIME_CSS_PATH, null, headers(null, null));
        eq(css.status(), 200);
        isTrue(css.contentType().startsWith("text/css"), css.contentType());
        assertNoCacheHeaders(css);
    }

    @Test("Given a published handoff page with a page grant over a model and the operator has opened the host shell and received the boot session and CSRF tokens; when the operator calls describe and call_kw with the session and CSRF headers and then repeats state-changing calls with invalid CSRF, Origin or Sec-Fetch-Site headers; then describe returns the page metadata, grant and result contract, call_kw returns the existing result and generation payload filtered by the page grant and operator ACL, and the invalid state-changing calls return 403 Problem Details without performing the operation")
    public void pageApiDescribeAndCallKwRunAsOperatorWithCsrfChecks() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        f.env().create("res.partner", Map.of("name", "Runtime Alpha", "email", "alpha@example.com"));
        f.env().create("res.partner", Map.of("name", "Runtime Beta", "email", "beta@example.com"));
        int pageId = publishedPage(f, "API page", 0, now);
        String token = tokenFor(f, pageId, "web", now);
        Shell shell = openShell(f, pageId, token);

        RpcServer.Reply describe = get(f, shell.path() + "/describe", shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(describe.status(), 200);
        assertNoCacheHeaders(describe);
        Map<String, Object> meta = Json.object(describe.json());
        eq(intOf(meta.get("page_id")), pageId);
        eq("API page", meta.get("name"));
        eq("published", meta.get("state"));
        isTrue(meta.get("grant") instanceof Map<?, ?>, "missing grant");
        isTrue(meta.get("result_contract") instanceof Map<?, ?>, "missing result contract");
        isFalse(describe.json().contains(token), "describe must not echo the page token");

        String searchBody = Json.stringify(Map.of("model", "res.partner", "method", "search_read",
                "args", List.of(List.of(List.of("name", "in",
                        List.of("Runtime Alpha", "Runtime Beta")))),
                "kwargs", Map.of("fields", List.of("name", "email"))));
        RpcServer.Reply read = post(f, shell.path() + "/call_kw", searchBody, shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(read.status(), 200);
        assertNoCacheHeaders(read);
        Map<String, Object> payload = Json.object(read.json());
        isTrue(payload.get("generation") instanceof Number, "missing generation");
        List<?> rows = (List<?>) payload.get("result");
        eq(rows.size(), 2);
        for (Object raw : rows) {
            Map<?, ?> row = (Map<?, ?>) raw;
            isTrue(row.containsKey("id"), "missing id");
            isTrue(row.containsKey("name"), "missing granted name field");
            isFalse(row.containsKey("email"), "ungranted field leaked");
        }

        String createBody = Json.stringify(Map.of("model", "res.partner", "method", "create",
                "args", List.of(Map.of("name", "Created via API"))));
        RpcServer.Reply denied = post(f, shell.path() + "/call_kw", createBody, shell.cookie(),
                headers(shell.sessionToken(), null));
        eq(denied.status(), 403);
        problem(denied);
        eq(0, f.env().search("res.partner",
                List.of(List.of("name", "=", "Created via API"))).size());

        RpcServer.Reply badCsrf = post(f, shell.path() + "/call_kw", createBody, shell.cookie(),
                headers(shell.sessionToken(), "wrong-csrf-token"));
        eq(badCsrf.status(), 403);
        problem(badCsrf);
        eq(0, f.env().search("res.partner",
                List.of(List.of("name", "=", "Created via API"))).size());

        RpcServer.Reply badOrigin = post(f, shell.path() + "/call_kw", createBody, shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken(), "http://evil.example", null));
        eq(badOrigin.status(), 403);
        problem(badOrigin);

        RpcServer.Reply badFetchSite = post(f, shell.path() + "/call_kw", createBody, shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken(), null, "cross-site"));
        eq(badFetchSite.status(), 403);
        problem(badFetchSite);
        eq(0, f.env().search("res.partner",
                List.of(List.of("name", "=", "Created via API"))).size());

        RpcServer.Reply created = post(f, shell.path() + "/call_kw", createBody, shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(created.status(), 200);
        isTrue(((Number) Json.object(created.json()).get("result")).intValue() > 0,
                "valid create must succeed");
        eq(1, f.env().search("res.partner",
                List.of(List.of("name", "=", "Created via API"))).size());

        RpcServer.Reply noSession = get(f, shell.path() + "/describe", shell.cookie(),
                headers(null, null));
        eq(noSession.status(), 404);
        Map<String, Object> missing = problem(noSession);
        isTrue(String.valueOf(missing.get("instance")).contains("<redacted>"),
                "instance must redact the token: " + missing.get("instance"));
        assertNoPageMetadata(noSession.json(), "API page", token);
    }

    @Test("Given published handoff pages for the bound operator with the host shell session and CSRF tokens; when the operator completes a page with a valid result, requests the completed shell and receipt, attempts further Page Operations, revokes another page and accesses a page with an expired token; then completion records the result and returns the completion payload, the completed shell is a static receipt without script and the receipt route returns the immutable snapshot, further Page Operations on completed pages are denied, revocation transitions the page to revoked, and revoked or expired access returns generic 404 Problem Details without page metadata")
    public void completionRevocationAndReceiptFollowTerminalRules() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int page1 = publishedPage(f, "Complete me", 0, now);
        String token1 = tokenFor(f, page1, "web", now);
        Shell shell1 = openShell(f, page1, token1);

        String completeBody = Json.stringify(Map.of("decision", "approve", "note", "looks good"));
        RpcServer.Reply completed = post(f, shell1.path() + "/complete", completeBody,
                shell1.cookie(), headers(shell1.sessionToken(), shell1.csrfToken()));
        eq(completed.status(), 200);
        Map<String, Object> done = Json.object(completed.json());
        eq("completed", done.get("state"));
        eq("approve", done.get("decision"));
        eq(intOf(done.get("version")), 1);
        eq("completed", f.env().read(AiHandoffDefs.PAGE, page1, "state"));
        isTrue(String.valueOf(f.env().read(AiHandoffDefs.PAGE, page1, "result_json"))
                .contains("looks good"), "result must be stored");

        RpcServer.Reply receiptShell = get(f, shell1.path(), shell1.cookie(), headers(null, null));
        eq(receiptShell.status(), 200);
        eq(receiptShell.contentType(), "text/html; charset=utf-8");
        assertNoCacheHeaders(receiptShell);
        isTrue(receiptShell.headers().get("Content-Security-Policy")
                .contains("default-src 'none'"), "receipt shell must be scriptless");
        String receiptHtml = receiptShell.json();
        isTrue(receiptHtml.contains("Completed"), "receipt shell must show completed state");
        isTrue(receiptHtml.contains("looks good"), "receipt shell must show the result");
        isFalse(receiptHtml.contains("<script"), "receipt shell must not contain script");
        isFalse(receiptHtml.contains("<iframe"), "receipt shell must not embed the page");

        RpcServer.Reply receipt = get(f, shell1.path() + "/receipt", shell1.cookie(),
                headers(shell1.sessionToken(), null));
        eq(receipt.status(), 200);
        assertNoCacheHeaders(receipt);
        Map<String, Object> snapshot = Json.object(receipt.json());
        eq("completed", snapshot.get("state"));
        isTrue(String.valueOf(snapshot.get("result")).contains("looks good"),
                "receipt snapshot must include the result");

        RpcServer.Reply callAfter = post(f, shell1.path() + "/call_kw",
                Json.stringify(Map.of("model", "res.partner", "method", "search_read",
                        "args", List.of(List.of()), "kwargs", Map.of())),
                shell1.cookie(), headers(shell1.sessionToken(), shell1.csrfToken()));
        eq(callAfter.status(), 404);
        problem(callAfter);
        RpcServer.Reply completeAfter = post(f, shell1.path() + "/complete", completeBody,
                shell1.cookie(), headers(shell1.sessionToken(), shell1.csrfToken()));
        eq(completeAfter.status(), 404);
        problem(completeAfter);
        RpcServer.Reply describeAfter = get(f, shell1.path() + "/describe", shell1.cookie(),
                headers(shell1.sessionToken(), shell1.csrfToken()));
        eq(describeAfter.status(), 404);
        problem(describeAfter);

        int page2 = publishedPage(f, "Revoke me", 0, now);
        String token2 = tokenFor(f, page2, "web", now);
        Shell shell2 = openShell(f, page2, token2);
        RpcServer.Reply revoked = post(f, shell2.path() + "/revoke",
                Json.stringify(Map.of("reason", "operator cancelled")), shell2.cookie(),
                headers(shell2.sessionToken(), shell2.csrfToken()));
        eq(revoked.status(), 200);
        eq("revoked", Json.object(revoked.json()).get("state"));
        eq("revoked", f.env().read(AiHandoffDefs.PAGE, page2, "state"));
        RpcServer.Reply revokedShell = get(f, shell2.path(), shell2.cookie(), headers(null, null));
        eq(revokedShell.status(), 404);
        problem(revokedShell);
        RpcServer.Reply revokedApi = get(f, shell2.path() + "/describe", shell2.cookie(),
                headers(shell2.sessionToken(), shell2.csrfToken()));
        eq(revokedApi.status(), 404);
        problem(revokedApi);

        int page3 = publishedPage(f, "Expire me", 0, now);
        String token3 = tokenFor(f, page3, "web", now);
        f.env().write(AiHandoffDefs.PAGE, List.of(page3),
                Map.of("token_expires_at", Instant.now().minusSeconds(60).toString()));
        RpcServer.Reply expiredToken = get(f, pathOf(page3, token3), cookieFor(f, f.operatorUid()),
                headers(null, null));
        eq(expiredToken.status(), 404);
        Map<String, Object> expiredProblem = problem(expiredToken);
        isFalse(expiredToken.json().contains(token3), "expired response leaked token");
        isTrue(String.valueOf(expiredProblem.get("instance")).contains("<redacted>"),
                "expired instance must redact token");
    }

    @Test("Given a published handoff page for the bound internal operator and an external-identity page; when anonymous, token-only, wrong-operator, wrong-token, revoked, expired-token, oversized-payload and wrong-method requests reach the Page Runtime and Page API; then denied access returns generic 404 Problem Details with type, title, status, detail and a token-redacted instance and no page metadata, oversized payloads return 413 Problem Details, unsupported methods return 405 Problem Details with Allow, every response is non-cacheable with nosniff and Referrer-Policy no-referrer, and audit records contain no page token, session token or CSRF token")
    public void deniedAccessProblemDetailsPayloadLimitsMethodsAndRedaction() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int pageId = publishedPage(f, "Secret page name", 0, now);
        String token = tokenFor(f, pageId, "web", now);
        String path = pathOf(pageId, token);
        String operatorCookie = cookieFor(f, f.operatorUid());
        String otherCookie = cookieFor(f, f.otherUid());

        RpcServer.Reply anonymous = get(f, path, null, headers(null, null));
        eq(anonymous.status(), 404);
        Map<String, Object> anonymousProblem = problem(anonymous);
        assertNoPageMetadata(anonymous.json(), "Secret page name", token);
        isTrue(String.valueOf(anonymousProblem.get("instance")).contains("<redacted>"),
                "instance must redact token: " + anonymousProblem.get("instance"));

        RpcServer.Reply tokenOnly = get(f, path, null, headers(null, null));
        eq(tokenOnly.status(), 404);
        problem(tokenOnly);

        RpcServer.Reply wrongOperator = get(f, path, otherCookie, headers(null, null));
        eq(wrongOperator.status(), 404);
        problem(wrongOperator);
        assertNoPageMetadata(wrongOperator.json(), "Secret page name", token);

        RpcServer.Reply wrongToken = get(f, pathOf(pageId, "wrong-token-value"), operatorCookie,
                headers(null, null));
        eq(wrongToken.status(), 404);
        Map<String, Object> wrongTokenProblem = problem(wrongToken);
        isFalse(wrongToken.json().contains("wrong-token-value"), "instance leaked raw token");
        isTrue(String.valueOf(wrongTokenProblem.get("instance")).contains("<redacted>"),
                "wrong token instance must be redacted");

        int externalPage = publishedPage(f, "External page", identity(f, "openid-1", now), now);
        String externalToken = tokenFor(f, externalPage, "chatbox", now);
        RpcServer.Reply externalWithoutSession = get(f, pathOf(externalPage, externalToken),
                operatorCookie, headers(null, null));
        eq(externalWithoutSession.status(), 404);
        problem(externalWithoutSession);
        assertNoPageMetadata(externalWithoutSession.json(), "External page", externalToken);

        SessionGrant externalGrant = HandoffPageSessionService.createSession(f.env(), externalPage,
                "chatbox", identityOf(f, externalPage), now);
        RpcServer.Reply externalDescribe = get(f, pathOf(externalPage, externalToken) + "/describe",
                null, headers(externalGrant.sessionToken(), null));
        eq(externalDescribe.status(), 200);
        assertNoCacheHeaders(externalDescribe);

        int revokedPage = publishedPage(f, "Revoked page", 0, now);
        String revokedToken = tokenFor(f, revokedPage, "web", now);
        HandoffPageService.revoke(f.env(), revokedPage, "test revocation", now);
        RpcServer.Reply revoked = get(f, pathOf(revokedPage, revokedToken),
                cookieFor(f, f.operatorUid()), headers(null, null));
        eq(revoked.status(), 404);
        problem(revoked);
        assertNoPageMetadata(revoked.json(), "Revoked page", revokedToken);

        Shell shell = openShell(f, pageId, token);
        String huge = Json.stringify(Map.of("note", "a".repeat(HandoffPageRuntime.MAX_API_BODY_BYTES + 64)));
        RpcServer.Reply oversized = post(f, shell.path() + "/complete", huge, shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(oversized.status(), 413);
        problem(oversized);
        isFalse(oversized.json().contains("aaaa"), "oversized response must not echo payload");

        RpcServer.Reply malformed = post(f, shell.path() + "/complete", "{bad", shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(malformed.status(), 400);
        problem(malformed);

        RpcServer.Reply wrongMethod = post(f, shell.path() + "/describe", "{}", shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(wrongMethod.status(), 405);
        problem(wrongMethod);
        isTrue(String.valueOf(wrongMethod.headers().get("Allow")).contains("GET"),
                "405 must advertise Allow: GET");

        RpcServer.Reply wrongMethod2 = f.server().handleWeb("DELETE",
                shell.path() + "/complete", null, null, shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(wrongMethod2.status(), 405);
        problem(wrongMethod2);
        isTrue(String.valueOf(wrongMethod2.headers().get("Allow")).contains("POST"),
                "405 must advertise Allow: POST");

        isTrue(HandoffPageRuntime.redactPath("/web/ai/handoff/7/secret-token/document")
                .equals("/web/ai/handoff/7/<redacted>/document"), "redactPath contract");
        isTrue(HandoffPageRuntime.redactPath("/web/ai/handoff/7/secret-token")
                .equals("/web/ai/handoff/7/<redacted>"), "redactPath shell contract");

        isTrue(auditCount(f, pageId, "access.denied", "denied") > 0, "denials must be audited");
        for (Map<String, Object> row : audits(f, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            String reason = String.valueOf(row.get("reason"));
            for (String secret : List.of(token, shell.sessionToken(), shell.csrfToken()))
                if (secret != null && !secret.isBlank()) {
                    isFalse(data.contains(secret), "audit data leaked secret");
                    isFalse(reason.contains(secret), "audit reason leaked secret");
                }
        }
    }

    private static int identityOf(Fixture f, int pageId) throws Exception {
        return intOf(f.env().read(AiHandoffDefs.PAGE, pageId, "operator_identity_id"));
    }

    @Test("Given the static Page Runtime host script and the host shell; when the host shell loads the sandboxed page document and exchanges bridge messages; then the host transfers a MessageChannel port only to the sandboxed iframe after load, ignores messages from other sources, accepts only the describe, call_kw, complete and revoke bridge methods, replies with ok result or ok error envelopes, and never exposes arbitrary HTTP requests, storage, cookies or privileged routes")
    public void messageChannelBridgeAndStaticScriptContract() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int pageId = publishedPage(f, "Bridge page", 0, now);
        String token = tokenFor(f, pageId, "web", now);
        RpcServer.Reply shellReply = get(f, pathOf(pageId, token),
                cookieFor(f, f.operatorUid()), headers(null, null));
        eq(shellReply.status(), 200);
        String html = shellReply.json();
        String runtime = AddonPackage.text("ai", "static/handoff/runtime.js");
        String css = AddonPackage.text("ai", "static/handoff/runtime.css");

        isTrue(html.contains("sandbox=\"allow-scripts\""), "iframe sandbox missing");
        isTrue(runtime.contains("MessageChannel"), "runtime must create a MessageChannel");
        isTrue(runtime.contains("postMessage"), "runtime must transfer the port");
        isTrue(runtime.contains("contentWindow"), "runtime must validate the frame source");
        isTrue(runtime.contains("event.source"), "runtime must validate message source");
        isTrue(runtime.contains("X-Jodoo-CSRF"), "runtime must send X-Jodoo-CSRF");
        isTrue(runtime.contains("X-Jodoo-Page-Session"),
                "runtime must send the Page Session header");
        for (String method : List.of("describe", "call_kw", "complete", "revoke"))
            isTrue(runtime.contains("\"" + method + "\""), "missing bridge method " + method);
        isTrue(runtime.contains("ok: true") && runtime.contains("ok: false"),
                "runtime must reply with ok envelopes");
        for (String forbidden : List.of("localStorage", "sessionStorage", "indexedDB",
                "document.cookie", "innerHTML", "eval(", "new Function", "http://", "https://"))
            isFalse(runtime.contains(forbidden), "runtime must not use " + forbidden);
        isFalse(css.contains("http://") || css.contains("https://"),
                "runtime CSS must not load external resources");
    }
}
