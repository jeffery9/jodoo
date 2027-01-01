package jodoo.addons.ai.models;

import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;

import java.util.List;

/**
 * Compatibility projection of the JDM Agent Handoff Page model classes for
 * direct registry composition in tests.
 */
public final class AiHandoffDefs {
    public static final String PAGE = "ai.agent.handoff_page";
    public static final String VERSION = "ai.agent.handoff_page.version";
    public static final String AUDIT = "ai.agent.handoff_page.audit";
    public static final String EXTERNAL_IDENTITY = "ai.agent.external_identity";
    public static final String SESSION = "ai.agent.handoff_page.session";
    public static final String EXCHANGE = "ai.agent.handoff_page.exchange";
    public static final String DELIVERY = "ai.agent.handoff_page.delivery";
    public static final String IDEMPOTENCY = "ai.agent.handoff_page.idempotency";
    public static final String OUTBOX = "ai.agent.handoff_page.outbox";
    public static final String EXTERNAL_OPERATOR_PROFILE =
            "ai.agent.external_operator_profile";
    public static final String IDENTITY_AUDIT = "ai.agent.identity.audit";
    public static final String VERIFICATION_CHALLENGE = "ai.agent.verification_challenge";

    public static final List<String> STATES = List.of(
            "draft", "published", "completed", "revoked", "expired");
    public static final List<String> CHECKPOINT_KINDS = List.of(
            "approval", "confirmation", "input", "selection", "exception", "custom");
    public static final List<String> CREATOR_KINDS = List.of(
            "user", "agent_role", "agent_session", "agent_run", "system");
    public static final List<String> DELIVERY_STATUSES = List.of(
            "pending", "delivered", "undelivered", "denied", "expired");

    private AiHandoffDefs() {}

    public static List<ModelDef> defs() {
        return ModelClassCompiler.compile("ai", AiHandoffModels.classes());
    }
}
