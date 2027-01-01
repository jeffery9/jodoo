package jodoo.addons.ai.models;

import jodoo.core.agent.AiTool;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.HandoffChannelSpec;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Java implementation of the {@code ai} addon Agent Handoff Page models and
 * Active Record operations (JAH-COMPAT-001): pages, immutable versions,
 * append-only audit events and external identities are ordinary addon-owned
 * ORM models published and withdrawn with the {@code ai} Registry generation.
 * Page mutations flow through {@link HandoffPageService} so versioning,
 * validation, lifecycle and audit rules cannot be bypassed by RPC writes.
 */
public final class AiHandoffModels implements AddonCode {
    @Override
    public String addon() { return "ai"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return classes();
    }

    public static List<Class<? extends Record<?>>> classes() {
        return List.of(AiAgentHandoffPage.class, AiAgentHandoffPageVersion.class,
                AiAgentHandoffPageAudit.class, AiAgentExternalIdentity.class,
                AiAgentHandoffPageSession.class, AiAgentHandoffPageExchange.class,
                AiAgentHandoffPageDelivery.class, AiAgentHandoffPageOutbox.class,
                AiAgentExternalOperatorProfile.class, AiAgentIdentityAudit.class,
                AiAgentVerificationChallenge.class, AiAgentHandoffPageIdempotency.class);
    }

    @Override
    public List<HandoffChannelSpec> handoffChannels() {
        return HandoffChannels.builtinChannels();
    }

    /** Schedules automatic outbox processing when the worker subsystem is present. */
    @Override
    public void postInit(Env env) {
        try {
            HandoffResultOutboxService.ensureCron(env, java.time.Instant.now());
        } catch (Exception e) {
            throw new IllegalStateException(
                    "cannot schedule handoff outbox processing: " + e.getMessage(), e);
        }
    }

    /** Withdraws the outbox schedule before the addon models and rows are removed. */
    @Override
    public void uninstall(Env env) {
        try {
            HandoffResultOutboxService.removeCron(env);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "cannot withdraw handoff outbox schedule: " + e.getMessage(), e);
        }
    }

    @Override
    public List<AiToolSpec> aiTools() {
        return List.of(
                tool(HandoffAgentService.TOOL_CREATE,
                        "Create a one-time handoff page for the bound operator",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "name", "string", "document", "string",
                                "document_format", "string", "checkpoint_kind", "string",
                                "grant_json", "object", "result_contract_json", "object",
                                "target_model", "string", "target_res_id", "integer",
                                "expires_at", "string", "publish", "boolean",
                                "channel", "string", "modes", "array",
                                "operator_user_id", "integer", "operator_identity_id", "integer",
                                "owning_session_id", "integer", "owning_run_id", "integer",
                                "owning_objective_id", "integer"),
                        Set.of("session_id", "idempotency_key", "name", "document",
                                "document_format", "checkpoint_kind", "grant_json",
                                "result_contract_json", "target_model", "target_res_id",
                                "expires_at", "publish", "channel", "modes", "operator_user_id",
                                "operator_identity_id", "owning_session_id", "owning_run_id",
                                "owning_objective_id"),
                        (AiTool) (env, args) -> HandoffAgentService.create(env, args,
                                java.time.Instant.now())),
                tool(HandoffAgentService.TOOL_UPDATE,
                        "Update a handoff page as its Creator session or run",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "page_id", "integer", "name", "string", "document", "string",
                                "document_format", "string", "grant_json", "object",
                                "result_contract_json", "object"),
                        Set.of("session_id", "idempotency_key", "page_id", "name", "document",
                                "document_format", "grant_json", "result_contract_json"),
                        (AiTool) (env, args) -> HandoffAgentService.update(env, args,
                                java.time.Instant.now())),
                tool(HandoffAgentService.TOOL_PUBLISH,
                        "Publish a draft handoff page as its Creator session or run",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "page_id", "integer"),
                        Set.of("session_id", "idempotency_key", "page_id"),
                        (AiTool) (env, args) -> HandoffAgentService.publish(env, args,
                                java.time.Instant.now())),
                tool(HandoffAgentService.TOOL_REVOKE,
                        "Revoke a handoff page as its Creator, bound Operator or system",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "page_id", "integer", "reason", "string"),
                        Set.of("session_id", "idempotency_key", "page_id", "reason"),
                        (AiTool) (env, args) -> HandoffAgentService.revoke(env, args,
                                java.time.Instant.now())),
                tool(HandoffAgentService.TOOL_DELIVER,
                        "Deliver a published handoff page descriptor to the bound operator",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "page_id", "integer", "channel", "string", "modes", "array"),
                        Set.of("session_id", "idempotency_key", "page_id", "channel", "modes"),
                        (AiTool) (env, args) -> HandoffAgentService.deliver(env, args,
                                java.time.Instant.now())),
                tool(HandoffAgentService.TOOL_REPLACE,
                        "Replace a delivered handoff page with a new page instance and re-deliver it",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "page_id", "integer", "name", "string", "document", "string",
                                "document_format", "string", "grant_json", "object",
                                "result_contract_json", "object", "channel", "string",
                                "modes", "array"),
                        Set.of("session_id", "idempotency_key", "page_id", "name", "document",
                                "document_format", "grant_json", "result_contract_json",
                                "channel", "modes"),
                        (AiTool) (env, args) -> HandoffAgentService.replace(env, args,
                                java.time.Instant.now())),
                tool(HandoffVerificationService.TOOL_START,
                        "Start a target-bound identity verification challenge for the owning session",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "channel", "string", "tenant", "string",
                                "target_model", "string", "target_res_id", "integer"),
                        Set.of("session_id", "idempotency_key", "channel", "tenant",
                                "target_model", "target_res_id"),
                        (AiTool) (env, args) -> HandoffVerificationService.start(env, args,
                                java.time.Instant.now())),
                tool(HandoffVerificationService.TOOL_STATUS,
                        "Observe the non-secret state of an identity verification challenge",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "handle", "string"),
                        Set.of("session_id", "idempotency_key", "handle"),
                        (AiTool) (env, args) -> HandoffVerificationService.status(env, args,
                                java.time.Instant.now())),
                tool(HandoffVerificationService.TOOL_PRESENT,
                        "Return the non-secret verification presentation for the bound target",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "handle", "string"),
                        Set.of("session_id", "idempotency_key", "handle"),
                        (AiTool) (env, args) -> HandoffVerificationService.present(env, args,
                                java.time.Instant.now())),
                tool(HandoffVerificationService.TOOL_RESUME,
                        "Resume the owning session with the verified operator principal",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "handle", "string"),
                        Set.of("session_id", "idempotency_key", "handle"),
                        (AiTool) (env, args) -> HandoffVerificationService.resume(env, args,
                                java.time.Instant.now())),
                tool(HandoffVerificationService.TOOL_ABORT,
                        "Abort an active identity verification challenge",
                        properties("session_id", "integer", "idempotency_key", "string",
                                "handle", "string", "reason", "string"),
                        Set.of("session_id", "idempotency_key", "handle", "reason"),
                        (AiTool) (env, args) -> HandoffVerificationService.abort(env, args,
                                java.time.Instant.now())),
                tool(HandoffAgentService.TOOL_DELIVERY_STATUS,
                        "Report the explicit delivery status of a handoff page to the Creator",
                        properties("session_id", "integer", "page_id", "integer"),
                        Set.of("session_id", "page_id"),
                        (AiTool) (env, args) -> HandoffAgentService.deliveryStatus(env, args,
                                java.time.Instant.now())));
    }

    private static AiToolSpec tool(String name, String description,
                                   Map<String, Object> properties, Set<String> allowedArgs,
                                   AiTool handler) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        return new AiToolSpec(name, description, schema, allowedArgs, handler);
    }

    private static Map<String, Object> properties(String... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            out.put(pairs[i], Map.of("type", pairs[i + 1]));
        return out;
    }
}
