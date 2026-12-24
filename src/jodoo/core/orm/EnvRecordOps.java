package jodoo.core.orm;

import jodoo.core.meta.MetaModel;
import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Composition-root adapter implementing {@link MetaModel.RecordOps} over {@link Env}.
 * Keeps {@code meta} free of any {@code orm} import while preserving Env's undo
 * boundary for meta-model projection and reload.
 */
public final class EnvRecordOps implements MetaModel.RecordOps {
    private final Env env;

    private EnvRecordOps(Env env) { this.env = env; }

    /** Factory bound to one manager/store pair; creates one Env per projection operation. */
    public static MetaModel.RecordOpsFactory factory(RegistryManager mgr, Store store) {
        return () -> new EnvRecordOps(new Env(mgr.current(), store));
    }

    @Override
    public List<Map<String, Object>> searchRead(String model, List<Object> domain, List<String> fields)
            throws Exception {
        return env.searchRead(model, domain, fields);
    }

    @Override
    public int create(String model, Map<String, Object> vals) throws Exception {
        return env.create(model, vals);
    }

    @Override
    public void write(String model, Collection<Integer> ids, Map<String, Object> vals) throws Exception {
        env.write(model, ids, vals);
    }

    @Override
    public void unlink(String model, Collection<Integer> ids) {
        env.unlink(model, ids);
    }
}
