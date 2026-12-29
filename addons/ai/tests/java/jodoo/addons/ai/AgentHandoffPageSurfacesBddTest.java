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
import jodoo.core.ir.AttachmentService;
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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_surfaces.feature. */
public class AgentHandoffPageSurfacesBddTest {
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
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        Env env = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        int extra = BddSupport.resGroup(env, "Handoff Surfaces", null);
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
                    "name", "surfaces " + model, "model_id", modelId(env, model),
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
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("SURFACES-MARKER"), null, grant,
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

    private static RpcServer.Reply get(Fixture f, String path, String cookie,
                                       Map<String, String> headers, String remoteAddress) {
        return f.server().handleWeb("GET", path, null, null, cookie, headers, remoteAddress);
    }

    private static RpcServer.Reply post(Fixture f, String path, String body, String cookie,
                                        Map<String, String> headers) {
        return f.server().handleWeb("POST", path, null, body, cookie, headers);
    }

    private static Shell openShell(Fixture f, int pageId, String token, int operatorUid,
                                   String remoteAddress) {
        String path = pathOf(pageId, token);
        String cookie = cookieFor(f, operatorUid);
        RpcServer.Reply reply = get(f, path, cookie, headers(null, null), remoteAddress);
        eq(reply.status(), 200);
        Map<String, Object> boot = bootOf(reply.json());
        return new Shell(path, cookie, str(boot.get("session_token")),
                str(boot.get("csrf_token")), reply.json());
    }

    private static Shell openShell(Fixture f, int pageId, String token, int operatorUid) {
        return openShell(f, pageId, token, operatorUid, null);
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

    @Test("Given a published handoff page whose grant allows the attachment action on ir.attachment and a partner record; when the operator lists, reads, uploads and removes attachments through the Page API call_kw contract; then attachment creates and writes use attachment validation with derived checksum, size and mimetype, ungranted or out-of-domain attachments and attachments without operator ACL are denied and audited, and every attachment operation is audited without attachment content")
    public void attachmentAccessRunsUnderGrantAndOperatorAcl() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int partner = f.env().create("res.partner", Map.of("name", "Attachment Partner"));
        String grant = grant(List.of(
                entry("res.partner", List.of("read", "search", "search_read", "call"),
                        null, List.of("name")),
                entry("ir.attachment", List.of("attachment"),
                        List.of(List.of("res_model", "=", "res.partner")),
                        List.of("name", "type", "res_model", "res_id", "datas", "mimetype",
                                "checksum", "file_size"))));
        int pageId = publishedPage(f, "Attachment page", grant, f.operatorUid(), 0, now);
        String token = tokenFor(f, pageId, f.operatorUid(), now);
        Shell shell = openShell(f, pageId, token, f.operatorUid());

        byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
        String base64 = Base64.getEncoder().encodeToString(bytes);
        Map<String, Object> upload = new LinkedHashMap<>();
        upload.put("name", "evidence.txt");
        upload.put("type", "binary");
        upload.put("res_model", "res.partner");
        upload.put("res_id", partner);
        upload.put("datas", base64);
        RpcServer.Reply created = callKw(f, shell, "ir.attachment", "create",
                List.of(upload), Map.of());
        eq(created.status(), 200);
        int attachmentId = ((Number) Json.object(created.json()).get("result")).intValue();
        isTrue(attachmentId > 0, "attachment id");
        eq(AttachmentService.checksum(bytes),
                str(f.env().read("ir.attachment", attachmentId, "checksum")));
        eq(bytes.length, intOf(f.env().read("ir.attachment", attachmentId, "file_size")));
        eq("text/plain", str(f.env().read("ir.attachment", attachmentId, "mimetype")));
        eq("Attachment Partner", str(f.env().read("ir.attachment", attachmentId, "res_name")));

        RpcServer.Reply read = callKw(f, shell, "ir.attachment", "read",
                List.of(List.of(attachmentId), List.of("name", "checksum", "file_size",
                        "mimetype", "datas", "description")), Map.of());
        eq(read.status(), 200);
        List<?> rows = (List<?>) Json.object(read.json()).get("result");
        eq(rows.size(), 1);
        Map<?, ?> row = (Map<?, ?>) rows.get(0);
        eq("evidence.txt", row.get("name"));
        eq(AttachmentService.checksum(bytes), row.get("checksum"));
        eq(bytes.length, intOf(row.get("file_size")));
        eq("text/plain", row.get("mimetype"));
        eq(base64, row.get("datas"));
        isFalse(row.containsKey("description"), "ungranted field must be filtered");

        RpcServer.Reply ungrantedWrite = callKw(f, shell, "ir.attachment", "write",
                List.of(List.of(attachmentId), Map.of("description", "hidden")), Map.of());
        eq(ungrantedWrite.status(), 403);
        problem(ungrantedWrite);
        eq(null, f.env().read("ir.attachment", attachmentId, "description"));

        RpcServer.Reply renamed = callKw(f, shell, "ir.attachment", "write",
                List.of(List.of(attachmentId), Map.of("name", "evidence-2.txt")), Map.of());
        eq(renamed.status(), 200);
        eq("evidence-2.txt", str(f.env().read("ir.attachment", attachmentId, "name")));
        eq(AttachmentService.checksum(bytes),
                str(f.env().read("ir.attachment", attachmentId, "checksum")));

        Map<String, Object> outside = new LinkedHashMap<>();
        outside.put("name", "bad.txt");
        outside.put("type", "binary");
        outside.put("res_model", "res.users");
        outside.put("res_id", f.operatorUid());
        outside.put("datas", Base64.getEncoder().encodeToString("bad".getBytes(
                StandardCharsets.UTF_8)));
        RpcServer.Reply outOfDomain = callKw(f, shell, "ir.attachment", "create",
                List.of(outside), Map.of());
        eq(outOfDomain.status(), 403);
        problem(outOfDomain);
        eq(0, f.env().search("ir.attachment",
                List.of(List.of("name", "=", "bad.txt"))).size());

        RpcServer.Reply removed = callKw(f, shell, "ir.attachment", "unlink",
                List.of(List.of(attachmentId)), Map.of());
        eq(removed.status(), 200);
        eq(0, f.env().search("ir.attachment",
                List.of(List.of("id", "=", attachmentId))).size());

        String readOnlyGrant = grant(List.of(
                entry("ir.attachment", List.of("read"), null, null)));
        int readOnlyPage = publishedPage(f, "Read only attachment", readOnlyGrant,
                f.operatorUid(), 0, now);
        String readOnlyToken = tokenFor(f, readOnlyPage, f.operatorUid(), now);
        Shell readOnlyShell = openShell(f, readOnlyPage, readOnlyToken, f.operatorUid());
        RpcServer.Reply ungranted = callKw(f, readOnlyShell, "ir.attachment", "search_read",
                List.of(List.of()), Map.of());
        eq(ungranted.status(), 403);
        problem(ungranted);

        String aclGrant = grant(List.of(
                entry("ir.attachment", List.of("attachment"), null, null)));
        int aclPage = publishedPage(f, "Acl attachment", aclGrant, f.otherUid(), 0, now);
        String aclToken = tokenFor(f, aclPage, f.otherUid(), now);
        Shell aclShell = openShell(f, aclPage, aclToken, f.otherUid());
        Map<String, Object> deniedUpload = new LinkedHashMap<>();
        deniedUpload.put("name", "acl-denied.txt");
        deniedUpload.put("type", "binary");
        deniedUpload.put("datas", Base64.getEncoder().encodeToString("nope".getBytes(
                StandardCharsets.UTF_8)));
        RpcServer.Reply aclDenied = callKw(f, aclShell, "ir.attachment", "create",
                List.of(deniedUpload), Map.of());
        eq(aclDenied.status(), 403);
        problem(aclDenied);
        eq(0, f.env().search("ir.attachment",
                List.of(List.of("name", "=", "acl-denied.txt"))).size());

        isTrue(auditCount(f, pageId, "operation", "success") >= 4,
                "attachment operations must be audited");
        isTrue(auditCount(f, pageId, "access.denied", "denied") >= 2,
                "attachment denials must be audited");
        assertNoSecrets(f, pageId, List.of(token, shell.sessionToken(), shell.csrfToken()));
        for (Map<String, Object> audit : audits(f, pageId))
            isFalse(String.valueOf(audit.get("data_json")).contains("hello"),
                    "audit must not store attachment content");
    }

    @Test("Given a published handoff page whose grant allows server_action on one ir.actions.server record and call on its target model; when the operator runs the granted server action and attempts ungranted, out-of-domain, forbidden-target and generic ir.actions.server CRUD operations through call_kw; then the granted action runs in the operator environment with ACL enforcement and returns its result, while every ungranted or forbidden attempt fails without executing side effects and is audited")
    public void grantedServerActionsExecuteAsOperatorAndDeniedAttemptsAreAudited() throws Exception {
        Fixture f = setup();
        Instant now = Instant.now();
        int partner = f.env().create("res.partner", Map.of("name", "Action Target"));
        int partnerModel = modelId(f.env(), "res.partner");
        int granted = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Read partner name", "state", "formula", "value", "name",
                "model_id", partnerModel));
        int ungranted = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Unauthorized write", "state", "code", "code_lang", "jodoo-script",
                "code", "record.write({'name': 'Unauthorized'})\nreturn 1",
                "model_id", partnerModel));
        int forbiddenTarget = f.env().create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Agent target", "state", "formula", "value", "1",
                "model_id", modelId(f.env(), "ai.agent")));
        String grant = grant(List.of(
                entry(IrDefs.IR_ACTIONS_SERVER, List.of("server_action"),
                        List.of(List.of("id", "=", granted)), null),
                entry("res.partner", List.of("read", "search", "call"), null, List.of("name")),
                entry("ai.agent", List.of("call"), null, null)));
        int pageId = publishedPage(f, "Server action page", grant, f.operatorUid(), 0, now);
        String token = tokenFor(f, pageId, f.operatorUid(), now);
        Shell shell = openShell(f, pageId, token, f.operatorUid());

        RpcServer.Reply ran = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(granted), Map.of("active_ids", List.of(partner))), Map.of());
        eq(ran.status(), 200);
        eq("Action Target", Json.object(ran.json()).get("result"));

        RpcServer.Reply denied = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(ungranted), Map.of("active_ids", List.of(partner))), Map.of());
        eq(denied.status(), 403);
        problem(denied);
        eq("Action Target", str(f.env().read("res.partner", partner, "name")));

        RpcServer.Reply forbidden = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(forbiddenTarget)), Map.of());
        eq(forbidden.status(), 403);
        problem(forbidden);

        RpcServer.Reply genericRead = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "search_read",
                List.of(List.of()), Map.of());
        eq(genericRead.status(), 403);
        problem(genericRead);
        RpcServer.Reply genericCreate = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "create",
                List.of(Map.of("name", "New action", "model_id", partnerModel)), Map.of());
        eq(genericCreate.status(), 403);
        problem(genericCreate);

        RpcServer.Reply kwargs = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(granted), Map.of("active_ids", List.of(partner),
                        "sudo", true)), Map.of());
        eq(kwargs.status(), 403);
        problem(kwargs);
        RpcServer.Reply mismatch = callKw(f, shell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(granted), Map.of("active_model", "res.users")), Map.of());
        eq(mismatch.status(), 403);
        problem(mismatch);

        String aclGrant = grant(List.of(
                entry(IrDefs.IR_ACTIONS_SERVER, List.of("server_action"),
                        List.of(List.of("id", "=", granted)), null),
                entry("res.partner", List.of("read", "search", "call"), null, List.of("name"))));
        int aclPage = publishedPage(f, "Acl server action", aclGrant, f.otherUid(), 0, now);
        String aclToken = tokenFor(f, aclPage, f.otherUid(), now);
        Shell aclShell = openShell(f, aclPage, aclToken, f.otherUid());
        RpcServer.Reply aclDenied = callKw(f, aclShell, IrDefs.IR_ACTIONS_SERVER, "run",
                List.of(List.of(granted), Map.of("active_ids", List.of(partner))), Map.of());
        eq(aclDenied.status(), 403);
        problem(aclDenied);

        isTrue(auditCount(f, pageId, "operation", "success") >= 1,
                "granted server action must be audited");
        isTrue(auditCount(f, pageId, "access.denied", "denied") >= 5,
                "denied server action attempts must be audited");
        assertNoSecrets(f, pageId, List.of(token, shell.sessionToken(), shell.csrfToken()));
    }

    @Test("Given a published handoff page and a configured Page API request budget per credential, page and network origin; when requests exceed the budget for one credential and origin; then responses return 429 Problem Details with Retry-After and non-cacheable isolation headers without performing the operation, the rate limit is audited without page token, session token or CSRF secrets, and another page, credential or network origin keeps its own budget")
    public void pageApiRateLimitsReturn429AndKeepPerCredentialBudgets() throws Exception {
        String maxKey = HandoffLimits.PROPERTY_PREFIX + "max_requests_per_window";
        String windowKey = HandoffLimits.PROPERTY_PREFIX + "rate_limit_window_seconds";
        String oldMax = System.getProperty(maxKey);
        String oldWindow = System.getProperty(windowKey);
        System.setProperty(maxKey, "3");
        System.setProperty(windowKey, "60");
        try {
            Fixture f = setup();
            Instant now = Instant.now();
            String grant = grant(List.of(
                    entry("res.partner", List.of("read", "search", "search_read", "create"),
                            null, List.of("name"))));
            int pageId = publishedPage(f, "Rate limited page", grant, f.operatorUid(), 0, now);
            String token = tokenFor(f, pageId, f.operatorUid(), now);
            Shell shell = openShell(f, pageId, token, f.operatorUid());

            eq(get(f, shell.path() + "/describe", shell.cookie(),
                    headers(shell.sessionToken(), shell.csrfToken())).status(), 200);
            eq(get(f, shell.path() + "/describe", shell.cookie(),
                    headers(shell.sessionToken(), shell.csrfToken())).status(), 200);

            RpcServer.Reply limited = callKw(f, shell, "res.partner", "create",
                    List.of(Map.of("name", "Rate Limited Partner")), Map.of());
            eq(limited.status(), 429);
            Map<String, Object> body = problem(limited);
            eq("urn:jodoo:problem:handoff/rate-limited", body.get("type"));
            String retryAfter = limited.headers().get("Retry-After");
            isTrue(retryAfter != null && Integer.parseInt(retryAfter) >= 1,
                    "missing Retry-After header");
            eq(0, f.env().search("res.partner",
                    List.of(List.of("name", "=", "Rate Limited Partner"))).size());

            boolean audited = false;
            for (Map<String, Object> row : audits(f, pageId))
                if ("rate limit exceeded".equals(row.get("reason"))) audited = true;
            isTrue(audited, "rate limit denial must be audited");
            assertNoSecrets(f, pageId, List.of(token, shell.sessionToken(), shell.csrfToken()));

            int otherPage = publishedPage(f, "Unlimited page", grant, f.operatorUid(), 0, now);
            String otherToken = tokenFor(f, otherPage, f.operatorUid(), now);
            Shell otherShell = openShell(f, otherPage, otherToken, f.operatorUid(),
                    "198.51.100.20");
            RpcServer.Reply otherDescribe = get(f, otherShell.path() + "/describe",
                    otherShell.cookie(), headers(otherShell.sessionToken(), otherShell.csrfToken()),
                    "198.51.100.20");
            eq(otherDescribe.status(), 200);
        } finally {
            restoreProperty(maxKey, oldMax);
            restoreProperty(windowKey, oldWindow);
        }
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }
}
