package jodoo.core.ir;

import jodoo.core.orm.Env;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Caller context handed to a compiled Java server action handler. */
public record ServerActionContext(Env env, int actionId, Map<String, Object> action,
                                  String activeModel, List<Integer> activeIds,
                                  Map<String, Object> context) {
    public ServerActionContext {
        activeIds = activeIds == null ? List.of() : List.copyOf(activeIds);
        Map<String, Object> safe = new LinkedHashMap<>();
        if (context != null)
            for (Map.Entry<String, Object> entry : context.entrySet())
                if (entry.getKey() != null && entry.getValue() != null)
                    safe.put(entry.getKey(), entry.getValue());
        context = Map.copyOf(safe);
    }

    /** Reads a field of the underlying ir.actions.server record. */
    public Object get(String field) { return action == null ? null : action.get(field); }

    /** Active model, falling back to the action's declared model_name. */
    public String model() {
        if (activeModel != null && !activeModel.isBlank()) return activeModel;
        Object name = get("model_name");
        return name == null ? null : String.valueOf(name);
    }

    /** Active record ids supplied by the webclient or RPC caller. */
    public List<Integer> ids() { return activeIds; }

    /** Reads an arbitrary key from the caller context. */
    public Object context(String key) { return context.get(key); }
}
