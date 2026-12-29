package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffDeliveryService.Recipient;
import jodoo.addons.ai.models.HandoffDeliveryService.Redemption;
import jodoo.addons.ai.models.HandoffJsonSchema;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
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
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_delivery.feature. */
public class AgentHandoffPageDeliveryBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\"],\"fields\":[\"name\"]}]}";

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules,
                           Env env, int companyUid, int adminUid, int operatorUid, int otherUid,
                           int groupUid) {}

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
        for (String model : List.of("res.partner", AiHandoffDefs.PAGE,
                AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION,
                AiHandoffDefs.EXCHANGE, AiHandoffDefs.DELIVERY)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        return new Fixture(manager, memory, modules, env, company, admin, operator, other, group);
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

    private static Env otherEnv(Fixture f) {
        return new Env(f.manager().current(), f.memory(), f.otherUid(), new AclService());
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1>"
                + "<script>document.body.dataset.ready='1';</script></body></html>";
    }

    private static int identity(Fixture f, String subject, Instant t0) throws Exception {
        return f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "chatbox", "tenant", "app-1", "subject", subject,
                "operator_user_id", f.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", t0.toString(), "active", true));
    }

    private static int publishedPage(Fixture f, String name, int identityId, Instant t0,
                                     String expiresAt) throws Exception {
        PageInput input = new PageInput(name, f.operatorUid(), identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("DELIVERY-MARKER"), null, GRANT,
                APPROVAL_CONTRACT, expiresAt);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), t0.plusSeconds(1));
        return id;
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "actor_uid", "operator_uid", "reason", "data_json", "channel"));
    }

    private static long auditCount(Env env, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static void assertNoSecretsInAudits(Env env, int pageId, List<String> secrets) {
        for (Map<String, Object> row : audits(env, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            isFalse(data.contains("DELIVERY-MARKER"), data);
            for (String secret : secrets)
                isFalse(data.contains(secret), "secret leaked into audit data: " + secret);
        }
    }

    private static Map<String, Object> deliveryRow(Fixture f, int pageId, int id) {
        return f.env().read(AiHandoffDefs.DELIVERY, List.of(id), List.of("page_id",
                "operator_user_id", "operator_identity_id", "channel", "modes",
                "delivery_ref_hash", "idempotency_key_hash", "state", "version",
                "expires_at", "consumed_at", "created_at")).get(0);
    }

    private static List<Integer> deliveries(Fixture f, int pageId) {
        return f.env().search(AiHandoffDefs.DELIVERY, List.of(List.of("page_id", "=", pageId)));
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    @Test("Given a published handoff page bound to an internal operator and a verified external identity; when the system delivers a descriptor to the bound operator with url and embed modes and repeats the delivery with the same Idempotency-Key; then the descriptor validates against JSON Schema 2020-12 and carries no token, session secret or exchange code, and the delivery reference is stored only as a hash, the repeat reuses the same delivery record with a rotated reference, and delivery status and version are recorded and audited without secrets")
    public void systemMediatedDeliveryDescriptorIsValidatedAndIdempotent() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-07-01T00:00:00Z");
        int identityId = identity(f, "openid-delivery-1", t0);
        int pageId = publishedPage(f, "Delivery", identityId, t0, null);
        Instant now = t0.plusSeconds(2);

        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                pageId, "chatbox", List.of("url", "embed"), "idem-key-1", now);
        String validated = HandoffJsonSchema.validateDescriptor(descriptor);
        Map<String, Object> parsed = Json.object(validated);
        eq(pageId, intOf(parsed.get("page_id")));
        eq(1, intOf(parsed.get("version")));
        eq("chatbox", parsed.get("channel"));
        eq(List.of("url", "embed"), parsed.get("modes"));
        eq(now.plus(HandoffDeliveryService.DELIVERY_TTL).toString(), parsed.get("expires_at"));
        String ref1 = String.valueOf(parsed.get("delivery_ref"));
        isTrue(ref1.length() >= 32, "delivery reference entropy");
        eq(6, parsed.size());
        isFalse(validated.contains("token"), "descriptor must not carry a token");
        isFalse(validated.contains("csrf"), "descriptor must not carry a CSRF secret");
        isFalse(validated.contains("exchange_code"), "descriptor must not carry an exchange code");

        List<Integer> ids = deliveries(f, pageId);
        eq(1, ids.size());
        Map<String, Object> row = deliveryRow(f, pageId, ids.get(0));
        isTrue(String.valueOf(row.get("delivery_ref_hash")).matches("[0-9a-f]{64}"),
                "delivery reference must be stored as a hash");
        isFalse(ref1.equals(row.get("delivery_ref_hash")), "plaintext ref must not be stored");
        isTrue(String.valueOf(row.get("idempotency_key_hash")).matches("[0-9a-f]{64}"),
                "idempotency key must be stored as a hash");
        eq("active", row.get("state"));
        eq(f.operatorUid(), intOf(row.get("operator_user_id")));
        eq(identityId, intOf(row.get("operator_identity_id")));
        eq(1, intOf(row.get("version")));
        eq("delivered", f.env().read(AiHandoffDefs.PAGE, pageId, "delivery_status"));
        eq(now.toString(), f.env().read(AiHandoffDefs.PAGE, pageId, "delivered_at"));
        eq(1, intOf(f.env().read(AiHandoffDefs.PAGE, pageId, "delivered_version")));
        eq(1L, auditCount(f.env(), pageId, "delivered", "success"));

        Instant repeatAt = now.plusSeconds(5);
        Map<String, Object> repeat = HandoffDeliveryService.deliverToBoundOperator(f.env(), pageId,
                "chatbox", List.of("url"), "idem-key-1", repeatAt);
        HandoffJsonSchema.validateDescriptor(repeat);
        String ref2 = String.valueOf(repeat.get("delivery_ref"));
        isFalse(ref1.equals(ref2), "idempotent repeat must rotate the reference");
        eq(ids, deliveries(f, pageId));
        Map<String, Object> afterRepeat = deliveryRow(f, pageId, ids.get(0));
        eq("active", afterRepeat.get("state"));
        eq(List.of("url"), Json.parse(String.valueOf(afterRepeat.get("modes"))));
        eq(repeatAt.plus(HandoffDeliveryService.DELIVERY_TTL).toString(),
                afterRepeat.get("expires_at"));
        eq(2L, auditCount(f.env(), pageId, "delivered", "success"));

        Throwable oldRef = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(operatorEnv(f), pageId, ref1, "url",
                        "chatbox", repeatAt.plusSeconds(1)));
        eq("handoff page is not available", oldRef.getMessage());
        Redemption redeemed = HandoffDeliveryService.redeemDelivery(operatorEnv(f), pageId, ref2,
                "url", "chatbox", repeatAt.plusSeconds(2));
        isTrue(redeemed.pageToken().length() >= 32, "page token entropy");
        isTrue(redeemed.pageLink().startsWith(HandoffDeliveryService.PAGE_LINK_PATH + pageId),
                redeemed.pageLink());

        int internalPage = publishedPage(f, "Internal delivery", 0, t0, null);
        Map<String, Object> internal = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                internalPage, "web", List.of("url"), "idem-internal", now);
        eq("web", internal.get("channel"));
        HandoffJsonSchema.validateDescriptor(internal);
        Redemption internalRedeem = HandoffDeliveryService.redeemDelivery(operatorEnv(f),
                internalPage, String.valueOf(internal.get("delivery_ref")), "url", "web",
                now.plusSeconds(1));
        isTrue(internalRedeem.pageLink().contains("?token="), internalRedeem.pageLink());

        assertNoSecretsInAudits(f.env(), pageId, List.of(ref1, ref2,
                redeemed.pageToken(), redeemed.exchangeCode() == null ? "-" : redeemed.exchangeCode()));
        assertNoSecretsInAudits(f.env(), internalPage,
                List.of(String.valueOf(internal.get("delivery_ref")),
                        internalRedeem.pageToken()));
    }

    @Test("Given a published page bound to an internal operator and a verified external identity; when delivery is attempted for another operator, another identity, a wrong channel, a missing idempotency key, an unsupported mode, an unpublished page or a revoked identity; then every attempt fails closed without a descriptor, records no delivery reference and is audited as denied without secrets")
    public void recipientVerificationFailsClosedForMismatchedOrUnsupportedDeliveries()
            throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-07-02T00:00:00Z");
        int identityId = identity(f, "openid-delivery-2", t0);
        int pageId = publishedPage(f, "Hostile delivery", identityId, t0, null);
        Instant now = t0.plusSeconds(2);

        List<Recipient> recipients = List.of(
                new Recipient(f.otherUid(), identityId, "chatbox"),
                new Recipient(f.operatorUid(), identityId + 999, "chatbox"),
                new Recipient(f.operatorUid(), 0, "chatbox"),
                new Recipient(f.operatorUid(), identityId, "email"));
        int index = 0;
        for (Recipient recipient : recipients) {
            int attempt = index++;
            Throwable denied = throwsOf(IllegalArgumentException.class,
                    () -> HandoffDeliveryService.deliver(f.env(), pageId, recipient,
                            List.of("url"), "idem-hostile-" + attempt, now.plusSeconds(attempt)));
            eq("handoff page is not available", denied.getMessage());
            isFalse(String.valueOf(denied.getMessage()).contains("delivery_ref"),
                    "failure must not contain a descriptor");
        }
        Throwable missingKey = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliver(f.env(), pageId,
                        new Recipient(f.operatorUid(), identityId, "chatbox"), List.of("url"),
                        "  ", now.plusSeconds(10)));
        eq("handoff page is not available", missingKey.getMessage());
        Throwable badMode = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliver(f.env(), pageId,
                        new Recipient(f.operatorUid(), identityId, "chatbox"),
                        List.of("iframe"), "idem-bad-mode", now.plusSeconds(11)));
        eq("handoff page is not available", badMode.getMessage());
        Throwable emptyModes = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliver(f.env(), pageId,
                        new Recipient(f.operatorUid(), identityId, "chatbox"), List.of(),
                        "idem-empty-modes", now.plusSeconds(12)));
        eq("handoff page is not available", emptyModes.getMessage());
        Throwable nullRecipient = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliver(f.env(), pageId, null, List.of("url"),
                        "idem-null", now.plusSeconds(13)));
        eq("handoff page is not available", nullRecipient.getMessage());

        eq(0, deliveries(f, pageId).size());
        eq("pending", f.env().read(AiHandoffDefs.PAGE, pageId, "delivery_status"));
        isTrue(f.env().read(AiHandoffDefs.PAGE, pageId, "delivery_ref_hash") == null,
                "denied delivery must not store a reference");
        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 8,
                "delivery refusals must be audited");

        int draftId = HandoffPageService.createDraft(f.env(), new PageInput("Draft delivery",
                f.operatorUid(), identityId, "user", f.adminUid(), null, 0, 0, 0, 0, 0,
                "approval", null, 0, doc("DELIVERY-MARKER"), null, GRANT, APPROVAL_CONTRACT,
                null), HandoffLimits.defaults(), t0);
        Throwable draft = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliverToBoundOperator(f.env(), draftId, "chatbox",
                        List.of("url"), "idem-draft", now.plusSeconds(14)));
        eq("handoff page is not available", draft.getMessage());
        eq(0, deliveries(f, draftId).size());
        isTrue(auditCount(f.env(), draftId, "access.denied", "denied") >= 1,
                "unpublished delivery must be audited");

        int revokedIdentity = identity(f, "openid-delivery-revoked", t0);
        int revokedPage = publishedPage(f, "Revoked identity", revokedIdentity, t0, null);
        f.env().write(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(revokedIdentity),
                Map.of("active", false));
        Throwable revoked = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliverToBoundOperator(f.env(), revokedPage,
                        "chatbox", List.of("url"), "idem-revoked", now.plusSeconds(15)));
        eq("handoff page is not available", revoked.getMessage());
        eq(0, deliveries(f, revokedPage).size());
        isTrue(auditCount(f.env(), revokedPage, "access.denied", "denied") >= 1,
                "revoked identity delivery must be audited");

        assertNoSecretsInAudits(f.env(), pageId, List.of("delivery_ref", "idem-hostile-0"));
    }

    @Test("Given delivered pages bound to an internal operator and a verified external identity; when the bound operator redeems the reference in url and embed modes and hostile callers replay, cross-page, wrong-channel, wrong-operator or expire the reference; then redemption consumes the reference, rotates and hashes the page token and returns a Page Link or one-time exchange code without storing plaintext, and replays, cross-page, wrong-channel, wrong-operator and expired references are denied and audited, and expired references are marked expired")
    public void deliveryRedemptionReturnsLinkOrExchangeAndIsSingleUse() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-07-03T00:00:00Z");
        int identityId = identity(f, "openid-delivery-3", t0);
        int pageId = publishedPage(f, "Redeem", identityId, t0, null);
        int otherPage = publishedPage(f, "Redeem other", identityId, t0, null);
        Instant now = t0.plusSeconds(2);

        Map<String, Object> urlDescriptor = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                pageId, "chatbox", List.of("url"), "idem-redeem-url", now);
        String urlRef = String.valueOf(urlDescriptor.get("delivery_ref"));
        int urlDeliveryId = deliveries(f, pageId).get(0);
        Env op = operatorEnv(f);
        Env other = otherEnv(f);

        Throwable wrongOperator = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(other, pageId, urlRef, "url",
                        "chatbox", now.plusSeconds(1)));
        eq("handoff page is not available", wrongOperator.getMessage());
        Throwable wrongChannel = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(op, pageId, urlRef, "url",
                        "email", now.plusSeconds(1)));
        eq("handoff page is not available", wrongChannel.getMessage());
        Throwable wrongMode = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(op, pageId, urlRef, "embed",
                        "chatbox", now.plusSeconds(1)));
        eq("handoff page is not available", wrongMode.getMessage());
        Throwable crossPage = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(op, otherPage, urlRef, "url",
                        "chatbox", now.plusSeconds(1)));
        eq("handoff page is not available", crossPage.getMessage());
        eq("active", f.env().read(AiHandoffDefs.DELIVERY, urlDeliveryId, "state"));

        Redemption urlRedeem = HandoffDeliveryService.redeemDelivery(op, pageId, urlRef, "url",
                "chatbox", now.plusSeconds(2));
        eq("url", urlRedeem.mode());
        eq(1, urlRedeem.version());
        isTrue(urlRedeem.pageLink() != null && urlRedeem.pageLink().contains("?token="),
                String.valueOf(urlRedeem.pageLink()));
        isTrue(urlRedeem.exchangeCode() == null, "url mode must not return an exchange code");
        eq("consumed", f.env().read(AiHandoffDefs.DELIVERY, urlDeliveryId, "state"));
        eq(now.plusSeconds(2).toString(),
                f.env().read(AiHandoffDefs.DELIVERY, urlDeliveryId, "consumed_at"));
        String tokenHash = String.valueOf(f.env().read(AiHandoffDefs.PAGE, pageId, "token_hash"));
        isTrue(tokenHash.matches("[0-9a-f]{64}"), "page token must be stored as a hash");
        isFalse(tokenHash.contains(urlRedeem.pageToken()), "plaintext token must not be stored");
        notNull(f.env().read(AiHandoffDefs.PAGE, pageId, "token_expires_at"));
        isTrue(f.env().read(AiHandoffDefs.PAGE, pageId, "delivery_ref_hash") == null,
                "consumed delivery reference must be cleared from the page");
        eq(1L, auditCount(f.env(), pageId, "delivery.redeemed", "success"));

        Throwable replay = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(op, pageId, urlRef, "url",
                        "chatbox", now.plusSeconds(3)));
        eq("handoff page is not available", replay.getMessage());

        Map<String, Object> embedDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), pageId, "chatbox", List.of("embed"), "idem-redeem-embed",
                now.plusSeconds(4));
        Redemption embedRedeem = HandoffDeliveryService.redeemDelivery(op, pageId,
                String.valueOf(embedDescriptor.get("delivery_ref")), "embed", "chatbox",
                now.plusSeconds(5));
        eq("embed", embedRedeem.mode());
        isTrue(embedRedeem.exchangeCode() != null && embedRedeem.exchangeCode().length() >= 32,
                "embed mode must return a one-time exchange code");
        isTrue(embedRedeem.pageLink() == null, "embed mode must not return a Page Link");
        List<Integer> exchangeIds = f.env().search(AiHandoffDefs.EXCHANGE,
                List.of(List.of("page_id", "=", pageId)));
        eq(1, exchangeIds.size());
        Map<String, Object> exchange = f.env().read(AiHandoffDefs.EXCHANGE, exchangeIds,
                List.of("code_hash", "state", "channel")).get(0);
        eq("active", exchange.get("state"));
        eq("chatbox", exchange.get("channel"));
        isFalse(embedRedeem.exchangeCode().equals(exchange.get("code_hash")),
                "exchange code must be stored only as a hash");
        Throwable embedReplay = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(op, pageId,
                        String.valueOf(embedDescriptor.get("delivery_ref")), "embed", "chatbox",
                        now.plusSeconds(6)));
        eq("handoff page is not available", embedReplay.getMessage());

        int internalPage = publishedPage(f, "Internal embed", 0, t0, null);
        Map<String, Object> internalDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), internalPage, "web", List.of("url", "embed"), "idem-internal-embed", now);
        Throwable embedNoIdentity = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(op, internalPage,
                        String.valueOf(internalDescriptor.get("delivery_ref")), "embed", "web",
                        now.plusSeconds(1)));
        eq("handoff page is not available", embedNoIdentity.getMessage());
        eq("active", f.env().read(AiHandoffDefs.DELIVERY, deliveries(f, internalPage).get(0),
                "state"));

        int expirePage = publishedPage(f, "Expiring delivery", identityId, t0, null);
        Map<String, Object> expiringDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), expirePage, "chatbox", List.of("url"), "idem-expire", now);
        String expiringRef = String.valueOf(expiringDescriptor.get("delivery_ref"));
        int expiringId = deliveries(f, expirePage).get(0);
        Throwable expired = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(op, expirePage, expiringRef, "url",
                        "chatbox", now.plus(HandoffDeliveryService.DELIVERY_TTL).plusSeconds(1)));
        eq("handoff page is not available", expired.getMessage());
        eq("expired", f.env().read(AiHandoffDefs.DELIVERY, expiringId, "state"));

        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 5,
                "hostile redemption attempts must be audited");
        isTrue(auditCount(f.env(), otherPage, "access.denied", "denied") >= 1,
                "cross-page redemption must be audited");
        assertNoSecretsInAudits(f.env(), pageId, List.of(urlRef, urlRedeem.pageToken(),
                String.valueOf(embedDescriptor.get("delivery_ref")), embedRedeem.exchangeCode()));
        assertNoSecretsInAudits(f.env(), expirePage, List.of(expiringRef));
    }

    @Test("Given a valid handoff page descriptor for a bound operator; when descriptor validation is invoked with a missing required field, an extra transferable capability field, an unsupported mode, a non-positive page id and a non-RFC 3339 expires_at; then validation rejects each malformed descriptor with an error and the valid descriptor is accepted")
    public void descriptorSchemaRejectsMalformedOrCapabilityBearingDescriptors() {
        Map<String, Object> valid = new java.util.LinkedHashMap<>();
        valid.put("page_id", 7);
        valid.put("version", 1);
        valid.put("delivery_ref", "opaque-delivery-reference-value-123456");
        valid.put("modes", List.of("url", "embed"));
        valid.put("expires_at", "2026-08-01T10:30:00Z");
        valid.put("channel", "chatbox");
        String canonical = HandoffJsonSchema.validateDescriptor(valid);
        isTrue(canonical.contains("\"page_id\":7"), canonical);
        isTrue(canonical.contains("\"channel\":\"chatbox\""), canonical);

        Map<String, Object> missing = new java.util.LinkedHashMap<>(valid);
        missing.remove("delivery_ref");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(missing));

        Map<String, Object> capability = new java.util.LinkedHashMap<>(valid);
        capability.put("page_token", "transferable-page-token");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(capability));
        Map<String, Object> sessionSecret = new java.util.LinkedHashMap<>(valid);
        sessionSecret.put("session_secret", "transferable-session-secret");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(sessionSecret));
        Map<String, Object> exchange = new java.util.LinkedHashMap<>(valid);
        exchange.put("exchange_code", "one-time-code");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(exchange));

        Map<String, Object> badMode = new java.util.LinkedHashMap<>(valid);
        badMode.put("modes", List.of("url", "inline"));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(badMode));
        Map<String, Object> duplicateMode = new java.util.LinkedHashMap<>(valid);
        duplicateMode.put("modes", List.of("url", "url"));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(duplicateMode));
        Map<String, Object> emptyModes = new java.util.LinkedHashMap<>(valid);
        emptyModes.put("modes", List.of());
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(emptyModes));

        Map<String, Object> zeroPage = new java.util.LinkedHashMap<>(valid);
        zeroPage.put("page_id", 0);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(zeroPage));
        Map<String, Object> zeroVersion = new java.util.LinkedHashMap<>(valid);
        zeroVersion.put("version", 0);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(zeroVersion));

        Map<String, Object> badMonth = new java.util.LinkedHashMap<>(valid);
        badMonth.put("expires_at", "2026-13-45T99:99:99Z");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(badMonth));
        Map<String, Object> noOffset = new java.util.LinkedHashMap<>(valid);
        noOffset.put("expires_at", "2026-08-01T10:30:00");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(noOffset));
        Map<String, Object> badOffset = new java.util.LinkedHashMap<>(valid);
        badOffset.put("expires_at", "2026-08-01T10:30:00+99:99");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(badOffset));
        Map<String, Object> notAString = new java.util.LinkedHashMap<>(valid);
        notAString.put("expires_at", 1785570600);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffJsonSchema.validateDescriptor(notAString));

        Map<String, Object> offsetValid = new java.util.LinkedHashMap<>(valid);
        offsetValid.put("expires_at", "2026-08-01T12:30:00+02:00");
        isTrue(HandoffJsonSchema.validateDescriptor(offsetValid).contains("+02:00"),
                "RFC 3339 offset is accepted");
    }

    @Test("Given a delivered page whose Page Link token was issued by redemption; when the bound operator opens the page, and anonymous, token-only, forwarded, wrong-identity, wrong-token, expired-token and revoked-token callers attempt to open it, and the operator rotates or revokes the token; then only the valid token with a matching authenticated session opens the page at the delivered version, and denied attempts are audited without secrets, rotation invalidates the previous token, revocation denies access, completed pages open only as a read-only receipt, and page revocation or expiry invalidates the token and delivery references")
    public void pageLinkOpeningRequiresTokenAndMatchingAuthenticatedSession() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-07-04T00:00:00Z");
        int identityId = identity(f, "openid-delivery-4", t0);
        int pageId = publishedPage(f, "Link", identityId, t0, null);
        Instant now = t0.plusSeconds(2);
        Env op = operatorEnv(f);

        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                pageId, "chatbox", List.of("url"), "idem-link", now);
        Redemption redeem = HandoffDeliveryService.redeemDelivery(op, pageId,
                String.valueOf(descriptor.get("delivery_ref")), "url", "chatbox",
                now.plusSeconds(1));
        String token = redeem.pageToken();
        Instant openAt = now.plusSeconds(2);

        Map<String, Object> opened = HandoffDeliveryService.openPage(f.env(), pageId, token,
                f.operatorUid(), identityId, openAt);
        eq(pageId, intOf(opened.get("page_id")));
        eq("published", opened.get("state"));
        eq(1, intOf(opened.get("version")));
        isTrue(String.valueOf(opened.get("document")).contains("DELIVERY-MARKER"),
                "opened page must resolve the delivered document");
        eq(f.operatorUid(), intOf(opened.get("operator_user_id")));
        isTrue(opened.get("result") == null, "published page has no result");
        eq(1L, auditCount(f.env(), pageId, "page.opened", "success"));

        Throwable anonymous = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, token, 0, 0, openAt));
        eq("handoff page is not available", anonymous.getMessage());
        Throwable tokenOnly = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, token, 0, identityId,
                        openAt));
        eq("handoff page is not available", tokenOnly.getMessage());
        Throwable forwarded = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, token, f.otherUid(),
                        identityId, openAt));
        eq("handoff page is not available", forwarded.getMessage());
        Throwable wrongIdentity = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, token, f.operatorUid(),
                        identityId + 999, openAt));
        eq("handoff page is not available", wrongIdentity.getMessage());
        Throwable wrongToken = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, "bad-token",
                        f.operatorUid(), identityId, openAt));
        eq("handoff page is not available", wrongToken.getMessage());
        Throwable noToken = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, null, f.operatorUid(),
                        identityId, openAt));
        eq("handoff page is not available", noToken.getMessage());

        Instant expireAt = now.plusSeconds(1).plus(HandoffDeliveryService.TOKEN_TTL)
                .plusSeconds(1);
        Throwable expiredToken = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, token, f.operatorUid(),
                        identityId, expireAt));
        eq("handoff page is not available", expiredToken.getMessage());

        String rotated = HandoffDeliveryService.rotatePageToken(op, pageId, openAt);
        isFalse(rotated.equals(token), "rotation must issue a new token");
        Throwable oldToken = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, token, f.operatorUid(),
                        identityId, openAt.plusSeconds(1)));
        eq("handoff page is not available", oldToken.getMessage());
        Map<String, Object> reopened = HandoffDeliveryService.openPage(f.env(), pageId, rotated,
                f.operatorUid(), identityId, openAt.plusSeconds(2));
        eq("published", reopened.get("state"));
        Throwable otherRotate = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.rotatePageToken(otherEnv(f), pageId,
                        openAt.plusSeconds(3)));
        eq("handoff page is not available", otherRotate.getMessage());
        Throwable otherRevoke = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.revokePageToken(otherEnv(f), pageId,
                        openAt.plusSeconds(3)));
        eq("handoff page is not available", otherRevoke.getMessage());

        String second = HandoffDeliveryService.rotatePageToken(op, pageId, openAt.plusSeconds(4));
        HandoffDeliveryService.revokePageToken(op, pageId, openAt.plusSeconds(5));
        Throwable revokedToken = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), pageId, second, f.operatorUid(),
                        identityId, openAt.plusSeconds(6)));
        eq("handoff page is not available", revokedToken.getMessage());

        int completePage = publishedPage(f, "Complete link", identityId, t0, null);
        Map<String, Object> completeDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), completePage, "chatbox", List.of("url"), "idem-complete", now);
        Redemption completeRedeem = HandoffDeliveryService.redeemDelivery(op, completePage,
                String.valueOf(completeDescriptor.get("delivery_ref")), "url", "chatbox",
                now.plusSeconds(1));
        HandoffPageService.complete(op, completePage, Map.of("decision", "approve",
                "note", "done"), now.plusSeconds(2));
        Map<String, Object> receipt = HandoffDeliveryService.openPage(f.env(), completePage,
                completeRedeem.pageToken(), f.operatorUid(), identityId, now.plusSeconds(3));
        eq("completed", receipt.get("state"));
        eq("approve", receipt.get("result_decision"));
        Map<String, Object> result = Json.object(Json.stringify(receipt.get("result")));
        eq("approve", result.get("decision"));
        Throwable revokedReceiptToken = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), completePage,
                        completeRedeem.pageToken(), f.otherUid(), identityId,
                        now.plusSeconds(4)));
        eq("handoff page is not available", revokedReceiptToken.getMessage());

        int revokePage = publishedPage(f, "Revoke link", identityId, t0, null);
        Map<String, Object> revokeDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), revokePage, "chatbox", List.of("url"), "idem-revoke", now);
        Redemption revokeRedeem = HandoffDeliveryService.redeemDelivery(op, revokePage,
                String.valueOf(revokeDescriptor.get("delivery_ref")), "url", "chatbox",
                now.plusSeconds(1));
        HandoffPageService.revoke(f.env(), revokePage, "withdrawn", now.plusSeconds(2));
        Throwable revokedPageOpen = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), revokePage,
                        revokeRedeem.pageToken(), f.operatorUid(), identityId,
                        now.plusSeconds(3)));
        eq("handoff page is not available", revokedPageOpen.getMessage());
        isTrue(f.env().read(AiHandoffDefs.PAGE, revokePage, "token_hash") == null,
                "revoked page must clear the token hash");

        int expirePage = publishedPage(f, "Expire link", identityId, t0,
                t0.plusSeconds(60).toString());
        Map<String, Object> expireDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), expirePage, "chatbox", List.of("url"), "idem-expire-link", now);
        Redemption expireRedeem = HandoffDeliveryService.redeemDelivery(op, expirePage,
                String.valueOf(expireDescriptor.get("delivery_ref")), "url", "chatbox",
                now.plusSeconds(1));
        HandoffPageService.expire(f.env(), expirePage, t0.plusSeconds(61));
        Throwable expiredPageOpen = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(f.env(), expirePage,
                        expireRedeem.pageToken(), f.operatorUid(), identityId,
                        t0.plusSeconds(62)));
        eq("handoff page is not available", expiredPageOpen.getMessage());
        isTrue(f.env().read(AiHandoffDefs.PAGE, expirePage, "token_hash") == null,
                "expired page must clear the token hash");

        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 7,
                "link denials must be audited");
        assertNoSecretsInAudits(f.env(), pageId, List.of(token, rotated, second));
        assertNoSecretsInAudits(f.env(), completePage,
                List.of(completeRedeem.pageToken()));
        assertNoSecretsInAudits(f.env(), revokePage, List.of(revokeRedeem.pageToken()));
    }
}
