package jodoo.core.meta;

import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** HTTP adapter for meta-model introspection, declaration and record-driven evolution. */
public final class MetaAdmin {
    public record RpcOutcome(Object result, long generation) {}
    /** Immutable sentinel: request does not target a meta-model mutation. */
    public static final RpcOutcome PASSTHROUGH = new RpcOutcome(null, -1);

    private final RegistryManager mgr;
    private final Store store;
    private final MetaModel meta;
    private final MetaModelMutations mutations;

    public MetaAdmin(RegistryManager mgr, Store store, MetaModel.RecordOpsFactory ops) {
        this.mgr = mgr;
        this.store = store;
        this.meta = new MetaModel(mgr, store, ops);
        this.mutations = new MetaModelMutations(meta, mgr, store);
        try { meta.sync(); }
        catch (Exception e) { throw new IllegalStateException("meta-model sync failed", e); }
    }

    public MetaModel metaModel() { return meta; }

    /** Routes ir.model* create/write/unlink; other calls pass through to Env. */
    public RpcOutcome handleRpc(String model, String method,
                                List<?> args, Map<String, Object> kw) throws Exception {
        if (!MetaModelDefs.isDeclarationModel(model)) return PASSTHROUGH;
        Object result = switch (method) {
            case "create" -> {
                Map<String, Object> vals = asMap(args.get(0));
                long gen = mutations.create(model, vals).generation;
                yield findId(model, vals);
            }
            case "write" -> {
                mutations.write(model, ints(args.get(0)), asMap(args.get(1)));
                yield true;
            }
            case "unlink" -> {
                mutations.unlink(model, ints(args.get(0)));
                yield true;
            }
            default -> PASSTHROUGH;
        };
        if (result == PASSTHROUGH) return PASSTHROUGH;
        return new RpcOutcome(result, mgr.generation());
    }

    /** Handles /admin meta actions; returns null when the action is unknown. */
    public Map<String, Object> handle(String action, Map<String, Object> req) throws Exception {
        return switch (action) {
            case "get_meta_models" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("generation", mgr.generation());
                out.put("meta_models", meta.describe());
                yield out;
            }
            case "define_model" -> {
                meta.defineModel(req);
                yield summary();
            }
            case "meta_sync" -> {
                meta.sync();
                yield summary();
            }
            case "meta_reload" -> {
                meta.reload();
                yield summary();
            }
            default -> null;
        };
    }

    private Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generation", mgr.generation());
        out.put("models", mgr.current().models.size());
        return out;
    }

    private Object findId(String model, Map<String, Object> vals) {
        for (int id : store.ids(model)) {
            Map<String, Object> row = store.get(model, id);
            if (row == null) continue;
            if (model.equals(MetaModelDefs.IR_MODEL)
                    && str(vals.get("model")).equals(str(row.get("model")))) return id;
            if (model.equals(MetaModelDefs.IR_MODEL_FIELD)
                    && str(vals.get("name")).equals(str(row.get("name")))
                    && String.valueOf(vals.get("model_id")).equals(String.valueOf(row.get("model_id"))))
                return id;
            if (model.equals(MetaModelDefs.IR_MODEL_CONSTRAINT)
                    && str(vals.get("fields")).equals(str(row.get("fields")))
                    && str(vals.get("method")).equals(str(row.get("method")))
                    && String.valueOf(vals.get("model_id")).equals(String.valueOf(row.get("model_id"))))
                return id;
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static List<Integer> ints(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<Integer> out = new java.util.ArrayList<>();
        for (Object x : l) out.add(((Number) x).intValue());
        return out;
    }
}
