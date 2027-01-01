package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffDocument;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.CleanupResult;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffPageService.UpdateInput;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.Registry;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page.feature. */
public class AgentHandoffPageBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String CONFIRMATION_CONTRACT = "{\"type\":\"object\","
            + "\"required\":[\"decision\"],\"properties\":{\"decision\":"
            + "{\"enum\":[\"confirm\",\"cancel\"]}},\"additionalProperties\":false}";

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules,
                           Env env, int companyUid, int adminUid, int operatorUid, int otherUid) {}

    private static Fixture setup() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("ai");
        Env env = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(group));
        int operator = BddSupport.resUser(env, "operator", "Operator", company, List.of(group));
        int other = BddSupport.resUser(env, "other", "Other", company, List.of(group));
        return new Fixture(manager, memory, modules, env, company, admin, operator, other);
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1>"
                + "<script>document.body.dataset.ready='1';</script></body></html>";
    }

    private static String grant(String model, String... actions) {
        return "{\"authorization_details\":[{\"type\":\"jodoo.model\",\"model\":\"" + model
                + "\",\"actions\":[\"" + String.join("\",\"", actions) + "\"]}]}";
    }

    private static PageInput pageInput(Fixture f, String name, String document) {
        return pageInput(f, name, document, grant("res.partner", "search", "read"),
                APPROVAL_CONTRACT, "approval", null, 0, null);
    }

    private static PageInput pageInput(Fixture f, String name, String document, String grantJson,
                                       String contract, String checkpoint, String targetModel,
                                       int targetResId, String expiresAt) {
        return new PageInput(name, f.operatorUid(), 0, "user", f.adminUid(), null, 0, 0,
                0, 0, 0, checkpoint, targetModel, targetResId, document, null, grantJson,
                contract, expiresAt);
    }

    private static PageInput roleInput(Fixture f, String role, String name, String document) {
        return new PageInput(name, f.operatorUid(), 0, "agent_role", 0, role, 0, 0, 0, 0, 0,
                "approval", null, 0, document, null, grant("res.partner", "read"),
                APPROVAL_CONTRACT, null);
    }

    private static Map<String, Object> page(Env env, int pageId) {
        return env.read(AiHandoffDefs.PAGE, List.of(pageId), List.of("name", "state",
                "operator_user_id", "operator_identity_id", "creator_kind", "creator_uid",
                "checkpoint_kind", "target_model", "target_res_id", "document",
                "document_format", "version", "content_hash", "grant_json",
                "result_contract_json", "token_hash", "delivery_ref_hash", "delivery_status",
                "delivered_at", "delivered_version", "generation", "artifact_epoch",
                "expires_at", "created_at", "updated_at", "published_at", "completed_at",
                "revoked_at", "expired_at", "content_cleaned_at", "revoke_reason",
                "result_json", "result_decision", "completed_by_uid")).get(0);
    }

    private static List<Map<String, Object>> versions(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.VERSION,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.VERSION, ids, List.of("version", "document",
                "content_hash", "document_format", "document_bytes"));
    }

    private static int countVersions(Env env) {
        return env.search(AiHandoffDefs.VERSION, List.of()).size();
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "page_version",
                "specversion", "event_id", "source", "type", "subject", "event_time",
                "data_json", "actor_uid", "operator_uid", "outcome", "reason", "channel",
                "delivery_mode"));
    }

    private static Map<String, Object> lastAudit(Env env, int pageId, String eventType) {
        Map<String, Object> last = null;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type"))) last = row;
        return last;
    }

    private static long auditCount(Env env, int pageId, String eventType) {
        long count = 0;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type"))) count++;
        return count;
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    @Test("Given the ai addon installed with an internal operator and creator context; when I create a draft handoff page with a self-contained HTML5 document, grant and result contract; then the page record stores state draft, operator binding, creator, checkpoint, target, version 1 and content hash and the version row is immutable and the audit trail records a CloudEvents page.created event without secrets")
    public void createPersistsImmutableVersionAndAuditsCreation() throws Exception {
        Fixture f = setup();
        int partner = f.env().create("res.partner", Map.of("name", "Acme"));
        Instant now = Instant.parse("2026-01-01T10:00:00Z");
        PageInput input = pageInput(f, "Approve partner", doc("doc-1"),
                grant("res.partner", "search", "read"), APPROVAL_CONTRACT, "approval",
                "res.partner", partner, null);
        int pageId = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(),
                now);

        Map<String, Object> page = page(f.env(), pageId);
        eq("draft", page.get("state"));
        eq(f.operatorUid(), intOf(page.get("operator_user_id")));
        isNull(page.get("operator_identity_id"));
        eq("user", page.get("creator_kind"));
        eq(f.adminUid(), intOf(page.get("creator_uid")));
        eq("approval", page.get("checkpoint_kind"));
        eq("res.partner", page.get("target_model"));
        eq(partner, intOf(page.get("target_res_id")));
        eq(1, intOf(page.get("version")));
        String expectedHash = HandoffDocument.sha256Hex(
                doc("doc-1").getBytes(StandardCharsets.UTF_8));
        eq(expectedHash, page.get("content_hash"));
        eq(now.toString(), page.get("created_at"));
        eq(now.toString(), page.get("updated_at"));
        eq(f.manager().current().generation, (long) intOf(page.get("generation")));
        eq(HandoffDocument.HTML_FORMAT, page.get("document_format"));

        List<Map<String, Object>> versions = versions(f.env(), pageId);
        eq(1, versions.size());
        eq(1, intOf(versions.get(0).get("version")));
        eq(doc("doc-1"), versions.get(0).get("document"));
        eq(expectedHash, versions.get(0).get("content_hash"));

        int versionId = f.env().search(AiHandoffDefs.VERSION,
                List.of(List.of("page_id", "=", pageId))).get(0);
        Throwable immutable = throwsOf(IllegalArgumentException.class,
                () -> f.env().write(AiHandoffDefs.VERSION, List.of(versionId),
                        Map.of("document", "changed")));
        isTrue(String.valueOf(immutable.getMessage()).contains("records are immutable"),
                immutable.getMessage());
        throwsOf(IllegalArgumentException.class,
                () -> f.env().unlink(AiHandoffDefs.VERSION, List.of(versionId)));

        List<Map<String, Object>> audit = audits(f.env(), pageId);
        eq(1, audit.size());
        Map<String, Object> event = audit.get(0);
        eq("created", event.get("event_type"));
        eq("1.0", event.get("specversion"));
        eq("jodoo/addons/ai/handoff", event.get("source"));
        eq("jodoo.handoff.page.created", event.get("type"));
        eq("page:" + pageId + ":v1", event.get("subject"));
        eq(now.toString(), event.get("event_time"));
        eq("success", event.get("outcome"));
        eq(f.operatorUid(), intOf(event.get("operator_uid")));
        notNull(event.get("event_id"));
        Map<String, Object> data = Json.object(String.valueOf(event.get("data_json")));
        eq(pageId, intOf(data.get("page_id")));
        eq(1, intOf(data.get("page_version")));
        eq("created", data.get("event_type"));
        eq(f.operatorUid(), intOf(data.get("operator_uid")));
        eq("approval", data.get("checkpoint_kind"));
        isFalse(String.valueOf(event.get("data_json")).contains("token"),
                "audit data must not contain token metadata");

        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "RPC page");
        vals.put("operator_user_id", f.operatorUid());
        vals.put("creator_kind", "user");
        vals.put("creator_uid", f.adminUid());
        vals.put("checkpoint_kind", "confirmation");
        vals.put("document", doc("rpc"));
        vals.put("grant_json", grant("res.partner", "read"));
        vals.put("result_contract_json", CONFIRMATION_CONTRACT);
        Object rpcId = f.env().invoke(AiHandoffDefs.PAGE, List.of(), "create", vals);
        isTrue(((Number) rpcId).intValue() > pageId,
                "RPC create must persist through the versioned service");
        Throwable rpcWrite = throwsOf(IllegalArgumentException.class,
                () -> f.env().invoke(AiHandoffDefs.PAGE, List.of(pageId), "write",
                        List.of(pageId), Map.of("name", "direct")));
        isTrue(String.valueOf(rpcWrite.getMessage()).contains("versioned handoff operations"),
                rpcWrite.getMessage());
    }

    @Test("Given a draft handoff page; when I update its document and also submit malformed documents, grants or result contracts; then each valid update creates a new version with a new hash while prior versions remain unchanged and invalid documents, external subresources, oversized documents, wildcard grants and unsupported schemas are rejected with explicit errors")
    public void updateAppendsVersionAndRejectsInvalidInputs() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-01-01T10:00:00Z");
        int pageId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Update page", doc("v1")), HandoffLimits.defaults(), t0);
        String hash1 = String.valueOf(f.env().read(AiHandoffDefs.PAGE, pageId, "content_hash"));
        Instant t2 = t0.plusSeconds(300);
        int version = HandoffPageService.update(f.env(), pageId,
                new UpdateInput("Updated title", doc("v2"), null, null, null),
                HandoffLimits.defaults(), t2);
        eq(2, version);
        Map<String, Object> page = page(f.env(), pageId);
        eq(2, intOf(page.get("version")));
        eq("Updated title", page.get("name"));
        String hash2 = String.valueOf(page.get("content_hash"));
        isFalse(hash1.equals(hash2), "update must change the content hash");
        eq(t2.toString(), page.get("updated_at"));
        eq("draft", page.get("state"));

        List<Map<String, Object>> versions = versions(f.env(), pageId);
        eq(2, versions.size());
        Map<Integer, Map<String, Object>> byVersion = new LinkedHashMap<>();
        for (Map<String, Object> row : versions)
            byVersion.put(intOf(row.get("version")), row);
        eq(doc("v1"), byVersion.get(1).get("document"));
        eq(hash1, byVersion.get(1).get("content_hash"));
        eq(doc("v2"), byVersion.get(2).get("document"));
        eq(hash2, byVersion.get(2).get("content_hash"));
        eq(1L, auditCount(f.env(), pageId, "updated"));
        eq(t2.toString(), lastAudit(f.env(), pageId, "updated").get("event_time"));

        List<UpdateInput> invalid = List.of(
                new UpdateInput(null, "<html><body>no doctype</body></html>", null, null, null),
                new UpdateInput(null, doc("x").replace("<script>",
                        "<script src=\"https://evil.example/x.js\">"), null, null, null),
                new UpdateInput(null, doc("x").replace("</head>",
                        "<link rel=\"stylesheet\" href=\"https://evil.example/a.css\"></head>"),
                        null, null, null),
                new UpdateInput(null, doc("x").replace("<h1>x</h1>",
                        "<img src=\"https://evil.example/a.png\">"), null, null, null),
                new UpdateInput(null, doc("x").replace("<style>",
                        "<style>@import url(\"https://evil.example/a.css\");"), null, null, null),
                new UpdateInput(null, doc("x").replace("</head>",
                        "<meta http-equiv=\"refresh\" content=\"0;url=https://evil.example\"></head>"),
                        null, null, null),
                new UpdateInput(null, doc("x").replace("</head>",
                        "<base href=\"https://evil.example/\"></head>"), null, null, null),
                new UpdateInput(null, doc("x").replace("<h1>x</h1>",
                        "<iframe src=\"https://evil.example/\"></iframe>"), null, null, null),
                new UpdateInput(null, doc("x"), "text/plain", null, null),
                new UpdateInput(null, null, null,
                        "{\"authorization_details\":[{\"type\":\"jodoo.model\","
                                + "\"model\":\"*\",\"actions\":[\"read\"]}]}", null),
                new UpdateInput(null, null, null,
                        "{\"authorization_details\":[{\"type\":\"jodoo.model\","
                                + "\"model\":\"res.partner\",\"actions\":[\"*\"]}]}", null),
                new UpdateInput(null, null, null,
                        "{\"authorization_details\":[{\"type\":\"other\","
                                + "\"model\":\"res.partner\",\"actions\":[\"read\"]}]}", null),
                new UpdateInput(null, null, null,
                        grant("res.partner", "read"),
                        "{\"type\":\"object\",\"patternProperties\":{}}"),
                new UpdateInput(null, null, null, "not-json", null),
                new UpdateInput(null, null, null, null, "[]"));
        for (int i = 0; i < invalid.size(); i++) {
            int index = i;
            Throwable error = throwsOf(IllegalArgumentException.class,
                    () -> HandoffPageService.update(f.env(), pageId, invalid.get(index),
                            HandoffLimits.defaults(), t2));
            isTrue(error != null, "invalid update #" + i + " must fail explicitly");
        }
        eq(2, intOf(page(f.env(), pageId).get("version")));
        eq(doc("v2"), page(f.env(), pageId).get("document"));
        eq(2, versions(f.env(), pageId).size());
        isTrue(auditCount(f.env(), pageId, "access.denied") >= invalid.size(),
                "denied updates must be audited");
    }

    @Test("Given a draft handoff page and configurable limits; when I submit oversized documents, too many script or style blocks, invalid formats, malformed JSON grants or invalid JSON Schema contracts; then every hostile input fails explicitly and the page versions, state and audit trail stay unchanged")
    public void boundedLimitsAndHostileInputs() throws Exception {
        Fixture f = setup();
        Instant now = Instant.parse("2026-01-01T10:00:00Z");
        String base = "<!DOCTYPE html><html><head></head><body><p>pad</p></body></html>";
        int baseBytes = base.getBytes(StandardCharsets.UTF_8).length;
        HandoffLimits byteLimit = HandoffLimits.defaults().withMaxDocumentBytes(baseBytes + 10);
        String exact = base.replace("</body>", " ".repeat(10) + "</body>");
        eq(baseBytes + 10, exact.getBytes(StandardCharsets.UTF_8).length);
        int pageId = HandoffPageService.createDraft(f.env(), pageInput(f, "Bounded", exact),
                byteLimit, now);
        isTrue(pageId > 0, "document at the exact byte limit must be accepted");
        String tooBig = base.replace("</body>", " ".repeat(11) + "</body>");
        Throwable sizeErr = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.update(f.env(), pageId,
                        new UpdateInput(null, tooBig, null, null, null), byteLimit, now));
        isTrue(String.valueOf(sizeErr.getMessage()).contains("maximum size"),
                sizeErr.getMessage());

        HandoffLimits blockLimit = HandoffLimits.defaults()
                .withMaxScriptBlocks(1).withMaxStyleBlocks(1);
        String twoScripts = "<!DOCTYPE html><html><head><style>a{}</style></head>"
                + "<body><script>1;</script><script>2;</script></body></html>";
        Throwable scriptErr = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), pageInput(f, "Scripts", twoScripts),
                        blockLimit, now));
        isTrue(String.valueOf(scriptErr.getMessage()).contains("script blocks"),
                scriptErr.getMessage());
        String twoStyles = "<!DOCTYPE html><html><head><style>a{}</style>"
                + "<style>b{}</style></head><body></body></html>";
        Throwable styleErr = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), pageInput(f, "Styles", twoStyles),
                        blockLimit, now));
        isTrue(String.valueOf(styleErr.getMessage()).contains("style blocks"),
                styleErr.getMessage());
        String oneEach = "<!DOCTYPE html><html><head><style>a{}</style></head>"
                + "<body><script>1;</script></body></html>";
        isTrue(HandoffPageService.createDraft(f.env(), pageInput(f, "One each", oneEach),
                blockLimit, now) > 0, "document at exact block limits must be accepted");

        long generationBefore = f.manager().current().generation;
        List<UpdateInput> hostile = List.of(
                new UpdateInput(null, doc("x") + "\u0000", null, null, null),
                new UpdateInput(null, "not html", null, null, null),
                new UpdateInput(null, doc("x"), "application/xhtml+xml", null, null),
                new UpdateInput(null, null, null, "{", null),
                new UpdateInput(null, null, null, "[]", null),
                new UpdateInput(null, null, null,
                        "{\"authorization_details\":[{\"type\":\"jodoo.model\","
                                + "\"model\":\"res.partner\",\"actions\":[\"read\"],"
                                + "\"extra\":1}]}", null),
                new UpdateInput(null, null, null, null, "{\"type\":\"array\"}"),
                new UpdateInput(null, null, null, null,
                        "{\"type\":\"object\",\"$ref\":\"https://evil.example/schema\"}"));
        for (int i = 0; i < hostile.size(); i++) {
            int index = i;
            Throwable error = throwsOf(IllegalArgumentException.class,
                    () -> HandoffPageService.update(f.env(), pageId, hostile.get(index),
                            HandoffLimits.defaults(), now));
            isTrue(error != null, "hostile input #" + i + " must fail explicitly");
        }
        eq(1, intOf(page(f.env(), pageId).get("version")));
        eq(exact, page(f.env(), pageId).get("document"));
        eq(1, versions(f.env(), pageId).size());
        eq("draft", page(f.env(), pageId).get("state"));
        eq(generationBefore, f.manager().current().generation);
    }

    @Test("Given a draft handoff page with a result contract; when I publish, deliver, update, complete, revoke and expire the page across allowed and disallowed transitions; then only allowed transitions change state with audited actor, timestamp and reason and updates after delivery, duplicate completion and mutations of completed or revoked pages are rejected and audited")
    public void lifecycleTransitionsDeliveredFreezeAndOneTimeCompletion() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-01-01T10:00:00Z");
        int pageId = HandoffPageService.createDraft(f.env(), pageInput(f, "Lifecycle", doc("v1")),
                HandoffLimits.defaults(), t0);
        Instant t1 = t0.plusSeconds(60);
        HandoffPageService.publish(f.env(), pageId, HandoffLimits.defaults(), t1);
        Map<String, Object> page = page(f.env(), pageId);
        eq("published", page.get("state"));
        eq(t1.toString(), page.get("published_at"));
        eq(t1.toString(), lastAudit(f.env(), pageId, "published").get("event_time"));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.publish(f.env(), pageId, HandoffLimits.defaults(), t1));

        HandoffPageService.update(f.env(), pageId,
                new UpdateInput(null, doc("v2"), null, null, null),
                HandoffLimits.defaults(), t1.plusSeconds(1));
        eq(2, intOf(page(f.env(), pageId).get("version")));

        HandoffPageService.markDelivered(f.env(), pageId, "chatbox", t1.plusSeconds(2));
        page = page(f.env(), pageId);
        eq("delivered", page.get("delivery_status"));
        eq(2, intOf(page.get("delivered_version")));
        eq(t1.plusSeconds(2).toString(), page.get("delivered_at"));
        eq("chatbox", lastAudit(f.env(), pageId, "delivered").get("channel"));
        Throwable frozen = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.update(f.env(), pageId,
                        new UpdateInput(null, doc("v3"), null, null, null),
                        HandoffLimits.defaults(), t1.plusSeconds(3)));
        isTrue(String.valueOf(frozen.getMessage()).contains("frozen after delivery"),
                frozen.getMessage());
        eq(2, intOf(page(f.env(), pageId).get("version")));

        Env operatorEnv = f.env().withUser(f.operatorUid());
        Env otherEnv = f.env().withUser(f.otherUid());
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.complete(otherEnv, pageId,
                        Map.of("decision", "approve"), t1.plusSeconds(4)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.complete(operatorEnv, pageId,
                        Map.of("decision", "maybe"), t1.plusSeconds(4)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.complete(operatorEnv, pageId,
                        Map.of("note", "no decision"), t1.plusSeconds(4)));
        eq("published", page(f.env(), pageId).get("state"));

        Map<String, Object> completed = HandoffPageService.complete(operatorEnv, pageId,
                Map.of("decision", "approve", "note", "ok"), t1.plusSeconds(5));
        eq("completed", completed.get("state"));
        eq("approve", completed.get("decision"));
        page = page(f.env(), pageId);
        eq("completed", page.get("state"));
        eq("approve", page.get("result_decision"));
        eq(t1.plusSeconds(5).toString(), page.get("completed_at"));
        eq(f.operatorUid(), intOf(page.get("completed_by_uid")));
        isTrue(intOf(page.get("artifact_epoch")) >= 1);
        isNull(page.get("delivery_ref_hash"));
        Map<String, Object> completedAudit = lastAudit(f.env(), pageId, "completed");
        eq(f.operatorUid(), intOf(completedAudit.get("actor_uid")));
        eq("success", completedAudit.get("outcome"));
        eq("approve", Json.object(String.valueOf(completedAudit.get("data_json")))
                .get("decision"));

        Throwable duplicate = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.complete(operatorEnv, pageId,
                        Map.of("decision", "reject"), t1.plusSeconds(6)));
        isTrue(String.valueOf(duplicate.getMessage()).contains("already completed"),
                duplicate.getMessage());
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.update(operatorEnv, pageId,
                        new UpdateInput(null, doc("v4"), null, null, null),
                        HandoffLimits.defaults(), t1.plusSeconds(6)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.revoke(operatorEnv, pageId, "no", t1.plusSeconds(6)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.expire(f.env(), pageId, t1.plusSeconds(6)));
        eq("completed", page(f.env(), pageId).get("state"));

        int revokeId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Revoke me", doc("r1")), HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), revokeId, HandoffLimits.defaults(),
                t0.plusSeconds(1));
        f.env().write(AiHandoffDefs.PAGE, List.of(revokeId),
                Map.of("token_hash", "tok", "delivery_ref_hash", "ref"));
        HandoffPageService.revoke(f.env(), revokeId, "operator cancelled", t0.plusSeconds(2));
        Map<String, Object> revoked = page(f.env(), revokeId);
        eq("revoked", revoked.get("state"));
        eq("operator cancelled", revoked.get("revoke_reason"));
        eq(t0.plusSeconds(2).toString(), revoked.get("revoked_at"));
        isNull(revoked.get("token_hash"));
        isNull(revoked.get("delivery_ref_hash"));
        isTrue(intOf(revoked.get("artifact_epoch")) >= 1);
        Map<String, Object> revokedAudit = lastAudit(f.env(), revokeId, "revoked");
        eq("operator cancelled", revokedAudit.get("reason"));
        eq(f.env().uid, intOf(revokedAudit.get("actor_uid")));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.publish(f.env(), revokeId, HandoffLimits.defaults(),
                        t0.plusSeconds(3)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.update(f.env(), revokeId,
                        new UpdateInput(null, doc("x"), null, null, null),
                        HandoffLimits.defaults(), t0.plusSeconds(3)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.complete(operatorEnv, revokeId,
                        Map.of("decision", "approve"), t0.plusSeconds(3)));

        int expireId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Expire me", doc("e1"), grant("res.partner", "read"),
                        APPROVAL_CONTRACT, "approval", null, 0,
                        t0.plusSeconds(3600).toString()), HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), expireId, HandoffLimits.defaults(),
                t0.plusSeconds(1));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.expire(f.env(), expireId, t0.plusSeconds(10)));
        eq(1, HandoffPageService.expireDue(f.env(), t0.plusSeconds(3601)));
        Map<String, Object> expired = page(f.env(), expireId);
        eq("expired", expired.get("state"));
        eq(t0.plusSeconds(3601).toString(), expired.get("expired_at"));
        eq(0, HandoffPageService.expireDue(f.env(), t0.plusSeconds(3700)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.receipt(operatorEnv, expireId, t0.plusSeconds(3701)));

        int completedExpiry = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Complete before expiry", doc("ce"), grant("res.partner", "read"),
                        APPROVAL_CONTRACT, "approval", null, 0,
                        t0.plusSeconds(100).toString()), HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), completedExpiry, HandoffLimits.defaults(),
                t0.plusSeconds(1));
        HandoffPageService.complete(operatorEnv, completedExpiry, Map.of("decision", "approve"),
                t0.plusSeconds(2));
        eq(0, HandoffPageService.expireDue(f.env(), t0.plusSeconds(200)));
        eq("completed", page(f.env(), completedExpiry).get("state"));
        isTrue(auditCount(f.env(), pageId, "access.denied") >= 3,
                "denied transitions must be audited");
    }

    @Test("Given a published handoff page completed with a valid result payload; when the bound operator, an unrelated user and a denied attempt read the receipt or try operations; then only the bound operator reads the receipt snapshot with version, document, result and completion metadata and receipt access is audited and denied attempts are audited without page content")
    public void completedPageExposesImmutableReceiptToBoundOperatorOnly() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-01-02T08:00:00Z");
        int pageId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Receipt page", doc("receipt-doc")), HandoffLimits.defaults(), t0);
        Env operatorEnv = f.env().withUser(f.operatorUid());
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.receipt(operatorEnv, pageId, t0));
        HandoffPageService.publish(f.env(), pageId, HandoffLimits.defaults(), t0.plusSeconds(1));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.receipt(operatorEnv, pageId, t0.plusSeconds(2)));
        HandoffPageService.complete(operatorEnv, pageId,
                Map.of("decision", "approve", "note", "approved"), t0.plusSeconds(3));

        Map<String, Object> receipt = HandoffPageService.receipt(operatorEnv, pageId,
                t0.plusSeconds(4));
        eq(pageId, intOf(receipt.get("page_id")));
        eq("completed", receipt.get("state"));
        eq(1, intOf(receipt.get("version")));
        eq(doc("receipt-doc"), receipt.get("document"));
        eq("approve", receipt.get("result_decision"));
        Map<?, ?> result = (Map<?, ?>) receipt.get("result");
        eq("approve", result.get("decision"));
        eq("approved", result.get("note"));
        eq(f.operatorUid(), intOf(receipt.get("operator_user_id")));
        eq("Operator", receipt.get("operator_name"));
        eq(t0.plusSeconds(3).toString(), receipt.get("completed_at"));
        eq(t0.plusSeconds(3).toString(), receipt.get("completed_at"));
        Map<String, Object> opened = lastAudit(f.env(), pageId, "receipt.opened");
        eq(f.operatorUid(), intOf(opened.get("actor_uid")));
        eq("success", opened.get("outcome"));
        eq(t0.plusSeconds(4).toString(), opened.get("event_time"));

        Env otherEnv = f.env().withUser(f.otherUid());
        Throwable denied = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.receipt(otherEnv, pageId, t0.plusSeconds(5)));
        eq("handoff page is not available", denied.getMessage());
        Map<String, Object> deniedAudit = lastAudit(f.env(), pageId, "access.denied");
        eq("receipt", Json.object(String.valueOf(deniedAudit.get("data_json")))
                .get("operation"));
        eq(f.otherUid(), intOf(deniedAudit.get("actor_uid")));
        isFalse(String.valueOf(deniedAudit.get("data_json")).contains("receipt-doc"),
                "denied audit must not contain page content");

        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.complete(operatorEnv, pageId,
                        Map.of("decision", "reject"), t0.plusSeconds(6)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.update(operatorEnv, pageId,
                        new UpdateInput(null, doc("changed"), null, null, null),
                        HandoffLimits.defaults(), t0.plusSeconds(6)));
        Map<String, Object> after = HandoffPageService.receipt(operatorEnv, pageId,
                t0.plusSeconds(7));
        eq(doc("receipt-doc"), after.get("document"));
        eq("approve", ((Map<?, ?>) after.get("result")).get("decision"));

        Object rpcReceipt = operatorEnv.invoke(AiHandoffDefs.PAGE, List.of(pageId),
                "action_receipt");
        isTrue(rpcReceipt instanceof Map<?, ?>, "RPC receipt action must return the receipt map");
        Map<String, Object> systemReceipt = HandoffPageService.receipt(f.env(), pageId,
                t0.plusSeconds(8));
        eq(pageId, intOf(systemReceipt.get("page_id")));
    }

    @Test("Given completed, revoked and expired pages with versions and audit events older than retention; when retention cleanup runs with configured retention windows; then page content, versions and receipts are removed and the page record and audit trail remain with audited deletion and audit events older than the audit retention are pruned with an audited pruning event")
    public void retentionCleanupRemovesContentAndPrunesAuditWithAuditTrail() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2025-01-01T00:00:00Z");
        int completedId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Completed", doc("c-doc")), HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), completedId, HandoffLimits.defaults(),
                t0.plusSeconds(1));
        HandoffPageService.complete(f.env().withUser(f.operatorUid()), completedId,
                Map.of("decision", "approve"), t0.plusSeconds(2));
        int revokedId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Revoked", doc("r-doc")), HandoffLimits.defaults(), t0);
        HandoffPageService.revoke(f.env(), revokedId, "cancelled", t0.plusSeconds(3));
        int expiredId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Expired", doc("e-doc"), grant("res.partner", "read"),
                        APPROVAL_CONTRACT, "approval", null, 0, t0.plusSeconds(10).toString()),
                HandoffLimits.defaults(), t0);
        eq(1, HandoffPageService.expireDue(f.env(), t0.plusSeconds(20)));
        int activeId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Active", doc("a-doc")), HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), activeId, HandoffLimits.defaults(),
                t0.plusSeconds(1));
        int versionsBefore = countVersions(f.env());

        Instant cleanupAt = t0.plusSeconds(86400L * 91);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.cleanupRetention(f.env().withUser(f.operatorUid()),
                        cleanupAt, HandoffLimits.defaults()));
        CleanupResult result = HandoffPageService.cleanupRetention(f.env(), cleanupAt,
                HandoffLimits.defaults());
        eq(3, result.pagesCleaned());
        eq(3, result.versionsDeleted());
        eq(0, result.auditEventsPruned());
        eq(versionsBefore - 3, countVersions(f.env()));
        for (int id : List.of(completedId, revokedId, expiredId)) {
            Map<String, Object> page = page(f.env(), id);
            eq("", page.get("document"));
            eq("", page.get("result_json"));
            eq("", page.get("grant_json"));
            eq(cleanupAt.toString(), page.get("content_cleaned_at"));
            eq(0, versions(f.env(), id).size());
            Map<String, Object> deleted = lastAudit(f.env(), id, "deleted");
            notNull(deleted);
            eq("success", deleted.get("outcome"));
            eq("retention cleanup", deleted.get("reason"));
        }
        eq(doc("a-doc"), page(f.env(), activeId).get("document"));
        Throwable noReceipt = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.receipt(f.env().withUser(f.operatorUid()),
                        completedId, cleanupAt.plusSeconds(1)));
        isTrue(String.valueOf(noReceipt.getMessage()).contains("no longer available"),
                noReceipt.getMessage());
        CleanupResult again = HandoffPageService.cleanupRetention(f.env(),
                cleanupAt.plusSeconds(1), HandoffLimits.defaults());
        eq(0, again.pagesCleaned());
        eq(0, again.versionsDeleted());

        Instant pruneAt = t0.plusSeconds(86400L * 366);
        CleanupResult pruned = HandoffPageService.cleanupRetention(f.env(), pruneAt,
                HandoffLimits.defaults());
        isTrue(pruned.auditEventsPruned() > 0, "old audit events must be pruned");
        Map<String, Object> pruning = lastAudit(f.env(), completedId, "audit.pruned");
        notNull(pruning);
        eq(pruneAt.toString(), pruning.get("event_time"));
        eq("success", pruning.get("outcome"));
        notNull(page(f.env(), completedId));
        eq("completed", page(f.env(), completedId).get("state"));
    }

    @Test("Given a creator and an operator with the configured maximum number of active pages; when another draft page is created for the same creator or operator; then creation is rejected explicitly while completed, revoked and expired pages do not count toward the limit")
    public void activePageLimitsPerCreatorAndOperator() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
        HandoffLimits creatorLimit = HandoffLimits.defaults().withActivePageLimits(2, 100);
        int p1 = HandoffPageService.createDraft(f.env(), pageInput(f, "C1", doc("c1")),
                creatorLimit, t0);
        int p2 = HandoffPageService.createDraft(f.env(), pageInput(f, "C2", doc("c2")),
                creatorLimit, t0);
        Throwable creatorError = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), pageInput(f, "C3", doc("c3")),
                        creatorLimit, t0));
        isTrue(String.valueOf(creatorError.getMessage())
                .contains("active handoff page limit reached for creator"), creatorError.getMessage());
        HandoffPageService.publish(f.env(), p1, HandoffLimits.defaults(), t0.plusSeconds(1));
        HandoffPageService.complete(f.env().withUser(f.operatorUid()), p1,
                Map.of("decision", "approve"), t0.plusSeconds(2));
        int p3 = HandoffPageService.createDraft(f.env(), pageInput(f, "C3", doc("c3")),
                creatorLimit, t0.plusSeconds(3));
        isTrue(p3 > p2, "completed pages must not count toward the active limit");

        Fixture f2 = setup();
        HandoffLimits operatorLimit = HandoffLimits.defaults().withActivePageLimits(100, 2);
        int op1 = HandoffPageService.createDraft(f2.env(),
                roleInput(f2, "role-a", "OP1", doc("o1")), operatorLimit, t0);
        int op2 = HandoffPageService.createDraft(f2.env(),
                roleInput(f2, "role-b", "OP2", doc("o2")), operatorLimit, t0);
        Throwable operatorError = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f2.env(),
                        roleInput(f2, "role-c", "OP3", doc("o3")), operatorLimit, t0));
        isTrue(String.valueOf(operatorError.getMessage())
                .contains("active handoff page limit reached for operator"), operatorError.getMessage());
        HandoffPageService.revoke(f2.env(), op1, "done", t0.plusSeconds(1));
        int op3 = HandoffPageService.createDraft(f2.env(),
                roleInput(f2, "role-c", "OP3", doc("o3")), operatorLimit, t0.plusSeconds(2));
        isTrue(op3 > op2, "revoked pages must not count toward the active limit");
    }

    @Test("Given an external identity record with an Operator Principal; when a page is created bound to that external identity and operator, and when the identity or operator is inactive, unverified or mismatched; then the valid binding is recorded and invalid bindings are rejected with explicit errors")
    public void externalIdentitiesBindVerifiedOperatorPrincipal() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-03-01T00:00:00Z");
        int identity = f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "wechat", "tenant", "app-1", "subject", "openid-1",
                "display_name", "WeChat User", "operator_user_id", f.operatorUid(),
                "verification_method", "wechat_oauth", "verified_at", t0.toString(),
                "active", true));
        Throwable duplicate = throwsOf(IllegalArgumentException.class,
                () -> f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                        "channel", "wechat", "tenant", "app-1", "subject", "openid-1",
                        "operator_user_id", f.operatorUid())));
        isTrue(String.valueOf(duplicate.getMessage()).contains("external identity already exists"),
                duplicate.getMessage());

        PageInput externalInput = new PageInput("External", f.operatorUid(), identity, "user",
                f.adminUid(), null, 0, 0, 0, 0, 0, "approval", null, 0, doc("ext"), null,
                grant("res.partner", "read"), APPROVAL_CONTRACT, null);
        int pageId = HandoffPageService.createDraft(f.env(), externalInput,
                HandoffLimits.defaults(), t0);
        eq(identity, intOf(f.env().read(AiHandoffDefs.PAGE, pageId, "operator_identity_id")));

        int otherIdentity = f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "wechat", "tenant", "app-1", "subject", "openid-2",
                "operator_user_id", f.otherUid(), "verified_at", t0.toString(), "active", true));
        PageInput mismatch = new PageInput("Mismatch", f.operatorUid(), otherIdentity, "user",
                f.adminUid(), null, 0, 0, 0, 0, 0, "approval", null, 0, doc("x"), null,
                grant("res.partner", "read"), APPROVAL_CONTRACT, null);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), mismatch,
                        HandoffLimits.defaults(), t0));

        int unverified = f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "wechat", "tenant", "app-1", "subject", "openid-3",
                "operator_user_id", f.operatorUid(), "active", true));
        PageInput unverifiedInput = new PageInput("Unverified", f.operatorUid(), unverified,
                "user", f.adminUid(), null, 0, 0, 0, 0, 0, "approval", null, 0, doc("x"),
                null, grant("res.partner", "read"), APPROVAL_CONTRACT, null);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), unverifiedInput,
                        HandoffLimits.defaults(), t0));

        f.env().write(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identity),
                Map.of("active", false));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), externalInput,
                        HandoffLimits.defaults(), t0));
        f.env().write(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identity),
                Map.of("active", true));

        PageInput unknownIdentity = new PageInput("Unknown", f.operatorUid(), 9999, "user",
                f.adminUid(), null, 0, 0, 0, 0, 0, "approval", null, 0, doc("x"), null,
                grant("res.partner", "read"), APPROVAL_CONTRACT, null);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), unknownIdentity,
                        HandoffLimits.defaults(), t0));

        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", false));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), pageInput(f, "Inactive", doc("x")),
                        HandoffLimits.defaults(), t0));
        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", true));

        PageInput zeroOperator = new PageInput("Zero", 0, 0, "user", f.adminUid(), null, 0, 0,
                0, 0, 0, "approval", null, 0, doc("x"), null, grant("res.partner", "read"),
                APPROVAL_CONTRACT, null);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), zeroOperator,
                        HandoffLimits.defaults(), t0));

        int agentUser = BddSupport.resUser(f.env(), "agent.sales", "Agent Sales",
                f.companyUid(), List.of());
        PageInput agentOperator = new PageInput("Agent op", agentUser, 0, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("x"), null,
                grant("res.partner", "read"), APPROVAL_CONTRACT, null);
        Throwable agentErr = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.createDraft(f.env(), agentOperator,
                        HandoffLimits.defaults(), t0));
        isTrue(String.valueOf(agentErr.getMessage()).contains("agent principal"),
                agentErr.getMessage());

        int boundId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Binding", doc("b")), HandoffLimits.defaults(), t0);
        HandoffPageService.update(f.env(), boundId,
                new UpdateInput(null, doc("b2"), null, null, null),
                HandoffLimits.defaults(), t0.plusSeconds(1));
        eq(f.operatorUid(), intOf(page(f.env(), boundId).get("operator_user_id")));
        isNull(page(f.env(), boundId).get("operator_identity_id"));
    }

    @Test("Given installed handoff pages, versions and audit events; when the ai addon is uninstalled; then handoff models and records are withdrawn and the previous generation stays immutable")
    public void uninstallingAiAddonWithdrawsHandoffModelsAndRecords() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-04-01T00:00:00Z");
        int pageId = HandoffPageService.createDraft(f.env(),
                pageInput(f, "Uninstall", doc("u")), HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), pageId, HandoffLimits.defaults(), t0.plusSeconds(1));
        HandoffPageService.complete(f.env().withUser(f.operatorUid()), pageId,
                Map.of("decision", "approve"), t0.plusSeconds(2));
        long generationBefore = f.manager().current().generation;
        Registry pinned = f.manager().current();
        isFalse(versions(f.env(), pageId).isEmpty());
        isFalse(audits(f.env(), pageId).isEmpty());

        f.modules().uninstall("ai");
        isNull(f.manager().current().model(AiHandoffDefs.PAGE));
        isNull(f.manager().current().model(AiHandoffDefs.VERSION));
        isNull(f.manager().current().model(AiHandoffDefs.AUDIT));
        isNull(f.manager().current().model(AiHandoffDefs.EXTERNAL_IDENTITY));
        isTrue(f.manager().current().generation > generationBefore);
        isTrue(f.memory().ids(AiHandoffDefs.PAGE).isEmpty());
        isTrue(f.memory().ids(AiHandoffDefs.VERSION).isEmpty());
        isTrue(f.memory().ids(AiHandoffDefs.AUDIT).isEmpty());
        notNull("previous generation keeps the handoff page model", pinned.model(AiHandoffDefs.PAGE));
        notNull("previous generation keeps the handoff version model",
                pinned.model(AiHandoffDefs.VERSION));
        notNull("previous generation keeps the handoff audit model",
                pinned.model(AiHandoffDefs.AUDIT));
    }
}
