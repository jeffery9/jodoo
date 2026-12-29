package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffDeliveryService.Redemption;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageRuntime;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.http.SessionStore;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.IrDefs;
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

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_method_effects.feature. */
public class AgentHandoffPageMethodEffectsBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";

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
        modules.install("handoff_effect_demo");
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        Env env = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        int extra = BddSupport.resGroup(env, "Handoff Effects", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(group, extra));
        int operator = BddSupport.resUser(env, "operator", "Operator", company,
                List.of(group, extra));
        int other = BddSupport.resUser(env, "other", "Other", company, List.of(group));
        for (String model : List.of("res.partner", "res.users", "ir.model",
                AiHandoffDefs.PAGE, AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE,
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        for (String model : List.of(IrDefs.IR_ATTACHMENT, IrDefs.IR_ACTIONS_SERVER)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "effects " + model, "model_id", modelId(env, model),
                    "group_id", extra, "perm_read", true, "perm_write", true,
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

    private static Env operatorEnvFor(Fixture f, int uid) {
        return new Env(f.manager().current(), f.memory(), uid, new AclService());
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1></body></html>";
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static int intOf(Object raw) {
        return raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw));
    }

    private static String cookieFor(Fixture f, int uid) {
        SessionStore.Session session = f.sessions().create(uid, Map.of("uid", uid));
        return "session_id=" + session.id();
    }

    private static Map<String, String> headers(String sessionToken, String csrfToken) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("Host", "localhost:8069");
        out.put("Origin", "http://localhost:8069");
        out.put("Sec-Fetch-Site", "same-origin");
        if (sessionToken != null) out.put(HandoffPageRuntime.SESSION_HEADER, sessionToken);
        if (csrfToken != null) out.put(HandoffPageRuntime.CSRF_HEADER, csrfToken);
        return out;
    }

    private static Map<String, Object> entry(String model, List<String> actions,
                                             List<Object> domain, List<String> fields) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "jodoo.model");
        out.put("model", model);
        out.put("actions", actions);
        if (domain != null) out.put("domain", domain);
        if (fields != null) out.put("fields", fields);
        return out;
    }

    private static String grant(List<Map<String, Object>> entries) {
        return Json.stringify(Map.of("authorization_details", entries));
    }

    private static int publishedPage(Fixture f, String name, String grant, int operatorUid,
                                     int identityId, Instant now) throws Exception {
        PageInput input = new PageInput(name, operatorUid, identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("EFFECTS-MARKER"), null, grant,
                APPROVAL_CONTRACT, now.plusSeconds(3600).toString());
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), now);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), now.plusSeconds(1));
        return id;
    }

    private static String tokenFor(Fixture f, int pageId, int operatorUid, Instant now)
            throws Exception {
        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), pageId, "web", List.of("url"), "idem-" + pageId + "-" + operatorUid, now);
        Redemption redeemed = HandoffDeliveryService.redeemDelivery(
                operatorEnvFor(f, operatorUid), pageId,
                String.valueOf(descriptor.get("delivery_ref")), "url", "web", now.plusSeconds(2));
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

    private static Shell openShell(Fixture f, int pageId, String token, int operatorUid) {
        String path = pathOf(pageId, token);
        String cookie = cookieFor(f, operatorUid);
        RpcServer.Reply reply = get(f, path, cookie, headers(null, null));
        eq(reply.status(), 200);
        Map<String, Object> boot = bootOf(reply.json());
        return new Shell(path, cookie, str(boot.get("session_token")),
                str(boot.get("csrf_token")), reply.json());
    }

    private static RpcServer.Reply callKw(Fixture f, Shell shell, String model, String method,
                                          List<Object> args, Map<String, Object> kwargs) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("method", method);
        body.put("args", args);
        body.put("kwargs", kwargs);
        return post(f, shell.path() + "/call_kw", Json.stringify(body), shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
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

    private static void assertNoSecrets(Fixture f, int pageId, List<String> secrets) {
        for (Map<String, Object> row : audits(f, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            String reason = String.valueOf(row.get("reason"));
            for (String secret : secrets)
                if (secret != null && !secret.isBlank()) {
                    isFalse(data.contains(secret), "audit data leaked secret");
                    isFalse(reason.contains(secret), "audit reason leaked secret");
                }
        }
    }

    @Test("Given a published handoff page whose grant allows call and write on allowed partner records and the name field; when the bound operator invokes granted model methods that write inside and outside the grant; then in-grant method writes succeed, while ungranted models, out-of-domain records, ungranted fields and ungranted creates or unlinks fail closed, roll back every write and are audited without leaked values")
    public void methodSideEffectsStayInsideGrant() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int allowed = f.env().create("res.partner", Map.of("name", "Allowed"));
        int outside = f.env().create("res.partner", Map.of("name", "Outside"));
        String grant = grant(List.of(
                entry("res.partner", List.of("read", "search", "search_read", "call", "write"),
                        List.of(List.of("name", "!=", "Outside")), List.of("name"))));
        int pageId = publishedPage(f, "Method effects", grant, f.operatorUid(), 0, now);
        String token = tokenFor(f, pageId, f.operatorUid(), now);
        Shell shell = openShell(f, pageId, token, f.operatorUid());

        RpcServer.Reply renamed = callKw(f, shell, "res.partner", "handoff_rename",
                List.of(List.of(allowed), "Renamed"), Map.of());
        eq(renamed.status(), 200);
        eq("Renamed", Json.object(renamed.json()).get("result"));
        eq("Renamed", str(f.env().read("res.partner", allowed, "name")));

        RpcServer.Reply ungrantedField = callKw(f, shell, "res.partner", "handoff_touch_email",
                List.of(List.of(allowed), "leak@example.com"), Map.of());
        eq(ungrantedField.status(), 403);
        problem(ungrantedField);
        eq(null, f.env().read("res.partner", allowed, "email"));

        RpcServer.Reply outOfDomain = callKw(f, shell, "res.partner", "handoff_rename_other",
                List.of(List.of(allowed), outside, "Hacked"), Map.of());
        eq(outOfDomain.status(), 403);
        problem(outOfDomain);
        eq("Outside", str(f.env().read("res.partner", outside, "name")));

        RpcServer.Reply ungrantedModel = callKw(f, shell, "res.partner", "handoff_touch_user",
                List.of(List.of(allowed), f.otherUid(), "Hacked"), Map.of());
        eq(ungrantedModel.status(), 403);
        problem(ungrantedModel);
        eq("Other", str(f.env().read("res.users", f.otherUid(), "name")));

        RpcServer.Reply ungrantedCreate = callKw(f, shell, "res.partner", "handoff_create_partner",
                List.of("New Partner"), Map.of());
        eq(ungrantedCreate.status(), 403);
        problem(ungrantedCreate);
        eq(0, f.env().search("res.partner",
                List.of(List.of("name", "=", "New Partner"))).size());

        RpcServer.Reply ungrantedUnlink = callKw(f, shell, "res.partner", "handoff_unlink_partner",
                List.of(List.of(allowed), allowed), Map.of());
        eq(ungrantedUnlink.status(), 403);
        problem(ungrantedUnlink);
        isTrue(f.env().recordExists("res.partner", allowed), "unlink must be rolled back");

        RpcServer.Reply partial = callKw(f, shell, "res.partner",
                "handoff_rename_then_touch_user",
                List.of(List.of(allowed), "Partial", f.otherUid(), "Hacked"), Map.of());
        eq(partial.status(), 403);
        problem(partial);
        eq("Renamed", str(f.env().read("res.partner", allowed, "name")));
        eq("Other", str(f.env().read("res.users", f.otherUid(), "name")));

        isTrue(auditCount(f, pageId, "operation", "success") >= 1,
                "in-grant method call must be audited");
        isTrue(auditCount(f, pageId, "access.denied", "denied") >= 5,
                "out-of-grant method effects must be audited");
        assertNoSecrets(f, pageId, List.of(token, shell.sessionToken(), shell.csrfToken(),
                "leak@example.com", "Hacked", "Partial", "New Partner"));
    }

    @Test("Given a published handoff page whose grant allows a server action plus call and write on allowed partner records and the name field; when the bound operator runs granted server action scripts that write inside and outside the grant; then in-grant server action writes succeed, while scripts touching ungranted models, out-of-domain records or ungranted fields fail closed, roll back every write and are audited without leaked values")
    public void serverActionSideEffectsStayInsideGrant() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int allowed = f.env().create("res.partner", Map.of("name", "Allowed"));
        int outside = f.env().create("res.partner", Map.of("name", "Outside"));
        int partnerModel = modelId(f.env(), "res.partner");
        int okScript = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Rename partner", "state", "code", "code_lang", "jodoo-script",
                "code", "record.write({'name': 'Scripted'})\nreturn 'ok'",
                "model_id", partnerModel));
        int fieldScript = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Touch email", "state", "code", "code_lang", "jodoo-script",
                "code", "record.write({'email': 'script-leak@example.com'})\nreturn 'bad'",
                "model_id", partnerModel));
        int modelScript = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Touch user", "state", "code", "code_lang", "jodoo-script",
                "code", "env.model('res.users').browse(" + f.otherUid()
                        + ").write({'name': 'Scripted Hack'})\nreturn 'bad'",
                "model_id", partnerModel));
        int recordScript = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Touch outside", "state", "code", "code_lang", "jodoo-script",
                "code", "env.model('res.partner').browse(" + outside
                        + ").write({'name': 'Scripted Hack'})\nreturn 'bad'",
                "model_id", partnerModel));
        int partialScript = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Partial script", "state", "code", "code_lang", "jodoo-script",
                "code", "record.write({'name': 'Partial'})\nenv.model('res.users').browse("
                        + f.otherUid() + ").write({'name': 'Scripted Hack'})\nreturn 'bad'",
                "model_id", partnerModel));
        List<Integer> actionIds = List.of(okScript, fieldScript, modelScript, recordScript,
                partialScript);
        String grant = grant(List.of(
                entry(IrDefs.IR_ACTIONS_SERVER, List.of("server_action"),
                        List.of(List.of("id", "in", actionIds)), null),
                entry("res.partner", List.of("read", "search", "search_read", "call", "write"),
                        List.of(List.of("name", "!=", "Outside")), List.of("name"))));
        int pageId = publishedPage(f, "Server action effects", grant, f.operatorUid(), 0, now);
        String token = tokenFor(f, pageId, f.operatorUid(), now);
        Shell shell = openShell(f, pageId, token, f.operatorUid());

        RpcServer.Reply ok = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(okScript), Map.of("active_ids", List.of(allowed))), Map.of());
        eq(ok.status(), 200);
        eq("ok", Json.object(ok.json()).get("result"));
        eq("Scripted", str(f.env().read("res.partner", allowed, "name")));

        RpcServer.Reply ungrantedField = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(fieldScript), Map.of("active_ids", List.of(allowed))), Map.of());
        eq(ungrantedField.status(), 403);
        problem(ungrantedField);
        eq(null, f.env().read("res.partner", allowed, "email"));

        RpcServer.Reply ungrantedModel = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(modelScript), Map.of("active_ids", List.of(allowed))), Map.of());
        eq(ungrantedModel.status(), 403);
        problem(ungrantedModel);
        eq("Other", str(f.env().read("res.users", f.otherUid(), "name")));

        RpcServer.Reply outOfDomain = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(recordScript), Map.of("active_ids", List.of(allowed))), Map.of());
        eq(outOfDomain.status(), 403);
        problem(outOfDomain);
        eq("Outside", str(f.env().read("res.partner", outside, "name")));

        RpcServer.Reply partial = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(partialScript), Map.of("active_ids", List.of(allowed))), Map.of());
        eq(partial.status(), 403);
        problem(partial);
        eq("Scripted", str(f.env().read("res.partner", allowed, "name")));
        eq("Other", str(f.env().read("res.users", f.otherUid(), "name")));

        isTrue(auditCount(f, pageId, "operation", "success") >= 1,
                "in-grant server action must be audited");
        isTrue(auditCount(f, pageId, "access.denied", "denied") >= 4,
                "out-of-grant server action effects must be audited");
        assertNoSecrets(f, pageId, List.of(token, shell.sessionToken(), shell.csrfToken(),
                "script-leak@example.com", "Scripted Hack", "Partial"));
    }
}
