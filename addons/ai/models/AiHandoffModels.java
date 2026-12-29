package jodoo.addons.ai.models;

import jodoo.core.meta.Call;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
                new MethodSpec(AiHandoffDefs.PAGE, "action_receipt", AiHandoffModels::receiptPage));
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

    private static int firstId(Call call) {
        if (call.ids.isEmpty())
            throw new IllegalArgumentException("handoff page recordset is required");
        return call.ids.get(0);
    }
}
