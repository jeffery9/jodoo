package jodoo.addons.ai.models;

import jodoo.core.agent.AiTool;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.Call;
import jodoo.core.meta.HandoffChannelSpec;
import jodoo.core.meta.MethodKind;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;

import java.util.ArrayList;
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
    public List<ModelSpec> models() {
        List<ModelSpec> out = new ArrayList<>();
        for (jodoo.core.meta.ModelDef def : AiHandoffDefs.defs())
            out.add(new ModelSpec(def.name, def.recName, List.copyOf(def.fields),
                    def.abstractModel, List.of(), def.sqlConstraints, def.immutable));
        return out;
    }

    @Override
    public List<MethodSpec> methods() {
        return List.of(
                new MethodSpec(AiHandoffDefs.PAGE, "create", AiHandoffModels::createPage),
                new MethodSpec(AiHandoffDefs.PAGE, "write", AiHandoffModels::rejectWrite),
                new MethodSpec(AiHandoffDefs.PAGE, "unlink", AiHandoffModels::rejectUnlink),
                new MethodSpec(AiHandoffDefs.PAGE, "action_update_version",
                        AiHandoffModels::updatePage),
                new MethodSpec(AiHandoffDefs.PAGE, "action_publish", AiHandoffModels::publishPage),
                new MethodSpec(AiHandoffDefs.PAGE, "action_complete", AiHandoffModels::completePage),
                new MethodSpec(AiHandoffDefs.PAGE, "action_revoke", AiHandoffModels::revokePage),
                new MethodSpec(AiHandoffDefs.PAGE, "action_receipt", AiHandoffModels::receiptPage),
                new MethodSpec(AiHandoffDefs.OUTBOX, HandoffResultOutboxService.CRON_METHOD,
                        AiHandoffModels::processOutbox, MethodKind.MODEL));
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

    private static Object createPage(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        return HandoffPageService.createDraft(Env.of(call.env),
                HandoffPageService.pageInputFromVals(vals));
    }

    private static Object rejectWrite(Call call, Object... args) {
        throw new IllegalArgumentException(
                "handoff pages are updated through versioned handoff operations");
    }

    private static Object rejectUnlink(Call call, Object... args) {
        throw new IllegalArgumentException(
                "handoff pages are removed by retention cleanup or module uninstall");
    }

    @SuppressWarnings("unchecked")
    private static Object updatePage(Call call, Object... args) throws Exception {
        Map<String, Object> vals = args.length > 0 && args[0] instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
        return HandoffPageService.update(Env.of(call.env), firstId(call),
                HandoffPageService.updateInputFromVals(vals));
    }

    private static Object publishPage(Call call, Object... args) throws Exception {
        HandoffPageService.publish(Env.of(call.env), firstId(call));
        return true;
    }

    @SuppressWarnings("unchecked")
    private static Object completePage(Call call, Object... args) throws Exception {
        Map<String, Object> payload = args.length > 0 && args[0] instanceof Map<?, ?> map
                ? (Map<String, Object>) map : null;
        return HandoffPageService.complete(Env.of(call.env), firstId(call), payload);
    }

    private static Object revokePage(Call call, Object... args) throws Exception {
        Object reason = args.length > 0 ? args[0] : null;
        HandoffPageService.revoke(Env.of(call.env), firstId(call),
                reason == null ? null : String.valueOf(reason));
        return true;
    }

    private static Object receiptPage(Call call, Object... args) throws Exception {
        return HandoffPageService.receipt(Env.of(call.env), firstId(call));
    }

    private static Object processOutbox(Call call, Object... args) throws Exception {
        return HandoffResultOutboxService.processDue(Env.of(call.env),
                java.time.Instant.now());
    }

    private static int firstId(Call call) {
        if (call.ids.isEmpty())
            throw new IllegalArgumentException("handoff page recordset is required");
        return call.ids.get(0);
    }
}
