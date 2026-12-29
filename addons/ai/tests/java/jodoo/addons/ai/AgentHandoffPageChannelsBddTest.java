package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffChannels;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffIdentityService;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageOperations;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.HandoffChannelSpec;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_channels.feature. */
public class AgentHandoffPageChannelsBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]}},"
            + "\"additionalProperties\":false}";
    private static final String READ_GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"search\",\"read\"]}]}";
    private static final String READ_CREATE_GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"search\",\"search_read\",\"read\",\"create\"]}]}";
    private static final String SECRET_PROPERTY =
            "jodoo.ai.handoff.channel.signed_callback.secret";
    private static final String SECRET = "test-callback-secret-1";
    private static final String CHANNEL = "signed_callback";
    private static final String TENANT = "app-1";

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules, Env env,
                           int companyUid, int adminUid, int operatorUid, int otherUid,
                           int internalGroup, int limitedGroup) {}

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
        int internalGroup = BddSupport.resGroup(env, "Internal User", null);
        int limitedGroup = BddSupport.resGroup(env, "External Limited", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(internalGroup));
        int operator = BddSupport.resUser(env, "operator", "Operator", company,
                List.of(internalGroup));
        int other = BddSupport.resUser(env, "other", "Other", company, List.of(internalGroup));
        int partnerModel = modelId(env, "res.partner");
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "limited read partner", "model_id", partnerModel,
                "group_id", limitedGroup, "perm_read", true, "perm_write", false,
                "perm_create", false, "perm_unlink", false, "active", true));
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "internal full partner", "model_id", partnerModel,
                "group_id", internalGroup, "perm_read", true, "perm_write", true,
                "perm_create", true, "perm_unlink", true, "active", true));
        for (String model : List.of(AiHandoffDefs.PAGE, AiHandoffDefs.VERSION,
                AiHandoffDefs.AUDIT, AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION,
                AiHandoffDefs.EXCHANGE, AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY,
                AiHandoffDefs.OUTBOX, AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE,
                AiHandoffDefs.IDENTITY_AUDIT)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "limited handoff " + model, "model_id", modelId(env, model),
                    "group_id", limitedGroup, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        return new Fixture(manager, memory, modules, env, company, admin, operator, other,
                internalGroup, limitedGroup);
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id")))
            return intOf(row.get("id"));
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    private static long longOf(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        return 0L;
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1>"
                + "<script>document.body.dataset.ready='1';</script></body></html>";
    }

    private static int createPage(Fixture f, String name, int operatorUid, int identityId,
                                  String grant, Instant now) throws Exception {
        PageInput input = new PageInput(name, operatorUid, identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc(name), null, grant,
                APPROVAL_CONTRACT, null);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), now);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), now.plusSeconds(1));
        return id;
    }

    private static Map<String, Object> assertion(String subject, String display, String tenant,
                                                 String nonce, Instant now, String secret)
            throws Exception {
        long timestamp = now.getEpochSecond();
        String signature = HandoffChannels.sign(CHANNEL, tenant, subject, timestamp, nonce,
                secret);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", CHANNEL);
        out.put("tenant", tenant);
        out.put("subject", subject);
        out.put("display_name", display);
        out.put("timestamp", String.valueOf(timestamp));
        out.put("nonce", nonce);
        out.put("signature", signature);
        return out;
    }

    private static int createProfile(Fixture f, String channel, String tenant, int groupId,
                                     int companyId, boolean active) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", channel + " profile " + tenant);
        vals.put("channel", channel);
        vals.put("tenant", tenant);
        vals.put("group_ids", List.of(groupId));
        vals.put("company_id", companyId);
        vals.put("active", active);
        return f.env().create(AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, vals);
    }

    private static List<Map<String, Object>> identityAudits(Env env, int identityId) {
        List<Integer> ids = identityId > 0
                ? env.search(AiHandoffDefs.IDENTITY_AUDIT,
                        List.of(List.of("identity_id", "=", identityId)))
                : env.search(AiHandoffDefs.IDENTITY_AUDIT, List.of());
        return env.read(AiHandoffDefs.IDENTITY_AUDIT, ids, List.of("event_type", "outcome",
                "data_json", "actor_uid", "operator_uid", "channel", "reason", "identity_id",
                "specversion", "source", "type", "subject", "event_time"));
    }

    private static long identityAuditCount(Env env, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : identityAudits(env, 0))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static Map<String, Object> lastIdentityAudit(Env env, String eventType) {
        Map<String, Object> last = null;
        for (Map<String, Object> row : identityAudits(env, 0))
            if (eventType.equals(row.get("event_type"))) last = row;
        return last;
    }

    private static long pageAuditCount(Env env, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : env.searchRead(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)), List.of("event_type", "outcome")))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static void assertNoSecretInIdentityAudits(Env env, List<String> secrets) {
        for (Map<String, Object> row : identityAudits(env, 0)) {
            String data = String.valueOf(row.get("data_json"));
            for (String secret : secrets)
                isFalse(data.contains(secret), "identity audit must not contain secret: " + secret);
        }
    }

    @Test("Given the ai addon installed with generation-scoped handoff channels and declared capabilities and delivery modes; when delivery and redemption use a registered channel and supported modes, an unregistered channel, an unsupported mode for the channel or a channel without the required capability; then registered channels expose their declared capabilities and modes, unregistered channels, unsupported modes and missing capabilities fail closed with generic denial and audit without secrets, and uninstalling the ai addon withdraws all channel adapters with its generation")
    public void channelsDeclareCapabilitiesEnforceModesAndWithdrawWithGeneration() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-08-01T00:00:00Z");
        List<Map<String, Object>> described = HandoffChannels.describe(f.env());
        List<String> codes = new ArrayList<>();
        for (Map<String, Object> row : described) codes.add(String.valueOf(row.get("code")));
        for (String expected : List.of("chatbox", "web", "api", "wechat", "email",
                "signed_callback"))
            isTrue(codes.contains(expected), "missing registered channel: " + expected);
        HandoffChannelSpec signed = HandoffChannels.spec(f.env(), CHANNEL);
        notNull(signed);
        isTrue(signed.capabilities().externalIdentityVerification(),
                "signed callback must verify external identities");
        isTrue(signed.capabilities().recipientResolution(), "channel resolves recipients");
        isTrue(signed.capabilities().deliveryRedemption(), "channel redeems delivery refs");
        HandoffChannelSpec chatbox = HandoffChannels.spec(f.env(), "chatbox");
        isFalse(chatbox.capabilities().externalIdentityVerification(),
                "chatbox must not claim external identity verification");
        HandoffChannelSpec email = HandoffChannels.spec(f.env(), "email");
        eq(List.of("url"), email.capabilities().modes());
        isTrue(HandoffChannels.supportsModes(email, List.of("url")), "email supports url");
        isFalse(HandoffChannels.supportsModes(email, List.of("embed")),
                "email must not support embed");

        int pageId = createPage(f, "Channel enforcement", f.operatorUid(), 0, READ_GRANT, t0);
        Instant now = t0.plusSeconds(2);
        Map<String, Object> delivered = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                pageId, "chatbox", List.of("url"), "idem-channel-ok", now);
        eq("chatbox", delivered.get("channel"));
        HandoffDeliveryService.Redemption redeemed = HandoffDeliveryService.redeemDelivery(
                new Env(f.manager().current(), f.memory(), f.operatorUid(), new AclService()),
                pageId, String.valueOf(delivered.get("delivery_ref")), "url", "chatbox",
                now.plusSeconds(1));
        isTrue(redeemed.pageLink() != null && redeemed.pageLink().contains("?token="),
                "registered channel redemption returns a page link");

        long deniedBefore = pageAuditCount(f.env(), pageId, "access.denied", "denied");
        Throwable unregistered = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliverToBoundOperator(f.env(), pageId,
                        "carrier_pigeon", List.of("url"), "idem-unregistered", now.plusSeconds(2)));
        eq("handoff page is not available", unregistered.getMessage());
        Throwable unsupportedMode = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliverToBoundOperator(f.env(), pageId,
                        "email", List.of("embed"), "idem-email-embed", now.plusSeconds(3)));
        eq("handoff page is not available", unsupportedMode.getMessage());
        isTrue(pageAuditCount(f.env(), pageId, "access.denied", "denied") >= deniedBefore + 2,
                "unregistered channel and unsupported mode must be audited");

        long rejectedBefore = identityAuditCount(f.env(), "identity.rejected", "denied");
        Throwable noVerification = throwsOf(IllegalArgumentException.class,
                () -> HandoffIdentityService.resolveOrProvision(f.env(), "chatbox", TENANT,
                        assertion("user-x", "X", TENANT, "nonce-chatbox", now, SECRET), now));
        eq("identity verification failed", noVerification.getMessage());
        Throwable unregisteredChannel = throwsOf(IllegalArgumentException.class,
                () -> HandoffIdentityService.resolveOrProvision(f.env(), "carrier_pigeon",
                        TENANT, assertion("user-y", "Y", TENANT, "nonce-pigeon", now, SECRET), now));
        eq("identity verification failed", unregisteredChannel.getMessage());
        isTrue(identityAuditCount(f.env(), "identity.rejected", "denied") >= rejectedBefore + 2,
                "missing channel capability and unregistered channel must be audited");

        f.modules().uninstall("ai");
        Env after = new Env(f.manager().current(), f.memory());
        isTrue(HandoffChannels.describe(after).isEmpty(),
                "uninstall must withdraw channel adapters with the generation");
        isTrue(HandoffChannels.spec(after, "chatbox") == null,
                "uninstalled generation has no channels");
    }

    @Test("Given a registered signed-callback channel with a configured callback secret and an external-operator profile bound to the channel and tenant; when verified assertions arrive for a new subject, a repeated subject, another subject and a channel or tenant without a profile, and a page is bound to the resolved identity; then a unique external identity is recorded per channel, tenant and subject, a non-interactive shadow res.users principal with no password takes its groups and company only from the profile without copying internal user groups, repeated verification matches the same identity and principal, missing profiles and invalid assertions fail closed with audited rejections and no writes, and the bound page operates under the shadow principal's ACL intersected with the page grant")
    public void verifiedAssertionsResolveIdentitiesAndShadowPrincipals() throws Exception {
        System.setProperty(SECRET_PROPERTY, SECRET);
        try {
            Fixture f = setup();
            Instant t0 = Instant.parse("2026-08-02T00:00:00Z");
            int profileId = createProfile(f, CHANNEL, TENANT, f.limitedGroup(), f.companyUid(),
                    true);
            int partner = f.env().create("res.partner", Map.of("name", "Acme"));

            Map<String, Object> first = HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL,
                    TENANT, assertion("user-1", "Wei", TENANT, "nonce-1", t0, SECRET), t0);
            int identityId = intOf(first.get("identity_id"));
            int shadowUid = intOf(first.get("operator_user_id"));
            isTrue(identityId > 0 && shadowUid > 0, "identity and shadow principal resolved");
            eq(true, first.get("created"));
            eq(profileId, intOf(first.get("profile_id")));
            Map<String, Object> identity = f.env().read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(identityId), List.of("channel", "tenant", "subject", "display_name",
                            "operator_user_id", "verification_method", "verified_at",
                            "active")).get(0);
            eq(CHANNEL, identity.get("channel"));
            eq(TENANT, identity.get("tenant"));
            eq("user-1", identity.get("subject"));
            eq("Wei", identity.get("display_name"));
            eq(shadowUid, intOf(identity.get("operator_user_id")));
            eq("signed_callback", identity.get("verification_method"));
            eq(t0.toString(), identity.get("verified_at"));
            eq(true, identity.get("active"));

            Map<String, Object> shadow = f.env().read("res.users", List.of(shadowUid),
                    List.of("login", "name", "password", "active", "company_id", "company_ids",
                            "group_ids")).get(0);
            isTrue(String.valueOf(shadow.get("login"))
                            .startsWith(HandoffIdentityService.SHADOW_LOGIN_PREFIX),
                    "shadow login must use the non-interactive prefix");
            isTrue(shadow.get("password") == null
                            || String.valueOf(shadow.get("password")).isBlank(),
                    "shadow principal must have no password");
            eq(true, shadow.get("active"));
            eq(f.companyUid(), intOf(shadow.get("company_id")));
            eq(List.of(f.companyUid()), shadow.get("company_ids"));
            eq(List.of(f.limitedGroup()), shadow.get("group_ids"));
            isFalse(((List<?>) shadow.get("group_ids")).contains(f.internalGroup()),
                    "shadow principal must not copy internal user groups");
            eq(1L, identityAuditCount(f.env(), "identity.provisioned", "success"));

            Map<String, Object> repeat = HandoffIdentityService.resolveOrProvision(f.env(),
                    CHANNEL, TENANT, assertion("user-1", "Wei Updated", TENANT, "nonce-2",
                            t0.plusSeconds(5), SECRET), t0.plusSeconds(5));
            eq(false, repeat.get("created"));
            eq(identityId, intOf(repeat.get("identity_id")));
            eq(shadowUid, intOf(repeat.get("operator_user_id")));
            eq(1, f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size());
            Map<String, Object> repeatedIdentity = f.env().read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(identityId), List.of("display_name", "verified_at")).get(0);
            eq("Wei Updated", repeatedIdentity.get("display_name"));
            eq(t0.plusSeconds(5).toString(), repeatedIdentity.get("verified_at"));
            eq(1L, identityAuditCount(f.env(), "identity.matched", "success"));

            Map<String, Object> second = HandoffIdentityService.resolveOrProvision(f.env(),
                    CHANNEL, TENANT, assertion("user-2", "Ming", TENANT, "nonce-3",
                            t0.plusSeconds(6), SECRET), t0.plusSeconds(6));
            int secondIdentity = intOf(second.get("identity_id"));
            int secondUid = intOf(second.get("operator_user_id"));
            isTrue(secondIdentity > 0 && secondIdentity != identityId, "second subject is unique");
            isTrue(secondUid > 0 && secondUid != shadowUid, "second subject gets its own principal");
            eq(2, f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size());

            long rejectedBefore = identityAuditCount(f.env(), "identity.rejected", "denied");
            int identitiesBefore = f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size();
            int usersBefore = f.env().search("res.users", List.of()).size();
            Throwable noProfile = throwsOf(IllegalArgumentException.class,
                    () -> HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, "app-2",
                            assertion("user-3", "No Profile", "app-2", "nonce-4",
                                    t0.plusSeconds(7), SECRET), t0.plusSeconds(7)));
            eq("identity verification failed", noProfile.getMessage());
            eq(identitiesBefore, f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size());
            eq(usersBefore, f.env().search("res.users", List.of()).size());
            eq("external operator profile is not configured",
                    lastIdentityAudit(f.env(), "identity.rejected").get("reason"));
            Throwable tampered = throwsOf(IllegalArgumentException.class,
                    () -> HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, TENANT,
                            assertion("user-4", "Tampered", TENANT, "nonce-5",
                                    t0.plusSeconds(8), "wrong-secret"), t0.plusSeconds(8)));
            eq("identity verification failed", tampered.getMessage());
            isTrue(identityAuditCount(f.env(), "identity.rejected", "denied") >= rejectedBefore + 2,
                    "missing profile and invalid assertion must be audited");

            int pageId = createPage(f, "Shadow page", shadowUid, identityId,
                    READ_CREATE_GRANT, t0.plusSeconds(10));
            Env shadowEnv = new Env(f.manager().current(), f.memory(), shadowUid, new AclService());
            Instant opNow = t0.plusSeconds(12);
            List<Map<String, Object>> rows = HandoffPageOperations.searchRead(shadowEnv, pageId,
                    "res.partner", List.of(List.of("name", "=", "Acme")), List.of("name"),
                    null, null, null, opNow);
            eq(1, rows.size());
            eq("Acme", rows.get(0).get("name"));
            int partnersBefore = f.env().search("res.partner", List.of()).size();
            Throwable deniedCreate = throwsOf(AccessError.class,
                    () -> HandoffPageOperations.create(shadowEnv, pageId, "res.partner",
                            Map.of("name", "Forbidden"), opNow));
            isTrue(deniedCreate.getMessage().contains("create res.partner"),
                    String.valueOf(deniedCreate.getMessage()));
            eq(partnersBefore, f.env().search("res.partner", List.of()).size());
            isTrue(pageAuditCount(f.env(), pageId, "access.denied", "denied") >= 1,
                    "denied shadow create must be audited on the page");

            f.env().write("res.users", List.of(shadowUid), Map.of("password", "interactive-pass"));
            Throwable interactiveShadow = throwsOf(IllegalArgumentException.class,
                    () -> HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, TENANT,
                            assertion("user-1", "Wei", TENANT, "nonce-6", t0.plusSeconds(20),
                                    SECRET), t0.plusSeconds(20)));
            eq("identity verification failed", interactiveShadow.getMessage());
            eq("shadow operator principal must not allow interactive login",
                    lastIdentityAudit(f.env(), "identity.rejected").get("reason"));
            Map<String, Object> clearPassword = new LinkedHashMap<>();
            clearPassword.put("password", null);
            f.env().write("res.users", List.of(shadowUid), clearPassword);

            assertNoSecretInIdentityAudits(f.env(), List.of(SECRET, "nonce-1", "nonce-2",
                    "signature"));
        } finally {
            System.clearProperty(SECRET_PROPERTY);
        }
    }

    @Test("Given external identities resolved to shadow operator principals with active and completed pages; when the identity is revoked while an active page remains and again after no active page remains, and replayed, expired or tampered assertions are presented; then the active page denies access including read-only receipt once the identity is revoked, the shadow principal is deactivated rather than deleted only when no active page remains, provisioning, matching and deactivation are audited without secrets, and replayed, expired or tampered assertions are rejected and audited")
    public void revocationDeactivatesShadowPrincipalsAndRejectsBadAssertions() throws Exception {
        System.setProperty(SECRET_PROPERTY, SECRET);
        try {
            Fixture f = setup();
            Instant t0 = Instant.parse("2026-08-03T00:00:00Z");
            createProfile(f, CHANNEL, TENANT, f.limitedGroup(), f.companyUid(), true);

            Map<String, Object> active = HandoffIdentityService.resolveOrProvision(f.env(),
                    CHANNEL, TENANT, assertion("active-user", "Active", TENANT, "nonce-a1",
                            t0, SECRET), t0);
            int activeIdentity = intOf(active.get("identity_id"));
            int activeUid = intOf(active.get("operator_user_id"));
            int activePage = createPage(f, "Active page", activeUid, activeIdentity, READ_GRANT,
                    t0.plusSeconds(1));
            Env activeEnv = new Env(f.manager().current(), f.memory(), activeUid,
                    new AclService());

            Map<String, Object> done = HandoffIdentityService.resolveOrProvision(f.env(),
                    CHANNEL, TENANT, assertion("done-user", "Done", TENANT, "nonce-d1",
                            t0, SECRET), t0);
            int doneIdentity = intOf(done.get("identity_id"));
            int doneUid = intOf(done.get("operator_user_id"));
            int donePage = createPage(f, "Done page", doneUid, doneIdentity, READ_GRANT,
                    t0.plusSeconds(1));
            Env doneEnv = new Env(f.manager().current(), f.memory(), doneUid, new AclService());
            HandoffPageOperations.complete(doneEnv, donePage,
                    Map.of("decision", "approve"), t0.plusSeconds(5));
            eq("completed", f.env().read(AiHandoffDefs.PAGE, donePage, "state"));

            Map<String, Object> activeRevoke = HandoffIdentityService.revokeIdentity(f.env(),
                    activeIdentity, t0.plusSeconds(10));
            eq(true, activeRevoke.get("changed"));
            eq(false, activeRevoke.get("deactivated"));
            eq(1, intOf(activeRevoke.get("active_pages")));
            eq(false, f.env().read(AiHandoffDefs.EXTERNAL_IDENTITY, activeIdentity, "active"));
            eq(true, f.env().read("res.users", activeUid, "active"));
            Throwable deniedOps = throwsOf(IllegalArgumentException.class,
                    () -> HandoffPageOperations.describe(activeEnv, activePage,
                            t0.plusSeconds(11)));
            eq("handoff page is not available", deniedOps.getMessage());
            Throwable deniedReceipt = throwsOf(IllegalArgumentException.class,
                    () -> HandoffPageOperations.complete(activeEnv, activePage,
                            Map.of("decision", "approve"), t0.plusSeconds(12)));
            eq("handoff page is not available", deniedReceipt.getMessage());
            isTrue(pageAuditCount(f.env(), activePage, "access.denied", "denied") >= 2,
                    "denied active-page access after revocation must be audited");

            Map<String, Object> doneRevoke = HandoffIdentityService.revokeIdentity(f.env(),
                    doneIdentity, t0.plusSeconds(13));
            eq(true, doneRevoke.get("changed"));
            eq(true, doneRevoke.get("deactivated"));
            eq(0, intOf(doneRevoke.get("active_pages")));
            eq(false, f.env().read("res.users", doneUid, "active"));
            isTrue(f.env().recordExists("res.users", doneUid),
                    "shadow principal must be deactivated rather than deleted");
            eq(1L, identityAuditCount(f.env(), "principal.deactivated", "success"));

            HandoffPageService.revoke(f.env(), activePage, "operator done", t0.plusSeconds(15));
            Map<String, Object> cleanup = HandoffIdentityService.revokeIdentity(f.env(),
                    activeIdentity, t0.plusSeconds(16));
            eq(false, cleanup.get("changed"));
            eq(true, cleanup.get("deactivated"));
            eq(0, intOf(cleanup.get("active_pages")));
            eq(false, f.env().read("res.users", activeUid, "active"));
            isTrue(f.env().recordExists("res.users", activeUid),
                    "referenced shadow principal must not be deleted");

            long rejectedBefore = identityAuditCount(f.env(), "identity.rejected", "denied");
            Throwable revokedAssertion = throwsOf(IllegalArgumentException.class,
                    () -> HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, TENANT,
                            assertion("done-user", "Done", TENANT, "nonce-d2",
                                    t0.plusSeconds(17), SECRET), t0.plusSeconds(17)));
            eq("identity verification failed", revokedAssertion.getMessage());
            String replay = "nonce-replay-1";
            Map<String, Object> replayAssertion = assertion("replay-user", "Replay", TENANT,
                    replay, t0.plusSeconds(18), SECRET);
            HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, TENANT, replayAssertion,
                    t0.plusSeconds(18));
            Throwable replayed = throwsOf(IllegalArgumentException.class,
                    () -> HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, TENANT,
                            replayAssertion, t0.plusSeconds(19)));
            eq("identity verification failed", replayed.getMessage());
            Throwable expired = throwsOf(IllegalArgumentException.class,
                    () -> HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, TENANT,
                            assertion("expired-user", "Expired", TENANT, "nonce-expired",
                                    t0.plusSeconds(20), SECRET), t0.plusSeconds(400)));
            eq("identity verification failed", expired.getMessage());
            Map<String, Object> tampered = new LinkedHashMap<>(assertion("tamper-user",
                    "Tampered", TENANT, "nonce-tamper", t0.plusSeconds(21), SECRET));
            tampered.put("subject", "other-user");
            Throwable tamperedResult = throwsOf(IllegalArgumentException.class,
                    () -> HandoffIdentityService.resolveOrProvision(f.env(), CHANNEL, TENANT,
                            tampered, t0.plusSeconds(21)));
            eq("identity verification failed", tamperedResult.getMessage());
            isTrue(identityAuditCount(f.env(), "identity.rejected", "denied") >= rejectedBefore + 4,
                    "revoked identity, replay, expiry and tampering must be audited");

            isTrue(identityAuditCount(f.env(), "identity.provisioned", "success") >= 3,
                    "provisioning must be audited");
            isTrue(identityAuditCount(f.env(), "identity.revoked", "success") >= 2,
                    "revocation must be audited");
            Map<String, Object> provisionAudit = lastIdentityAudit(f.env(), "identity.provisioned");
            notNull(provisionAudit);
            eq("1.0", provisionAudit.get("specversion"));
            eq("jodoo/addons/ai/identity", provisionAudit.get("source"));
            assertNoSecretInIdentityAudits(f.env(), List.of(SECRET, "nonce-a1", "nonce-d1",
                    "nonce-replay-1", "signature"));
        } finally {
            System.clearProperty(SECRET_PROPERTY);
        }
    }
}
