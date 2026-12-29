package jodoo.core.web;

import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.store.Store;

import java.util.Map;

/**
 * Web shell around the ORM onchange core: keeps the existing constructor
 * signature for the web protocol and RPC dispatchers.
 */
public final class OnchangeService {
    private final Store store;
    private final AccessControl acl;

    public OnchangeService(RegistryManager manager, Store store, AccessControl acl) {
        if (manager == null || store == null)
            throw new IllegalArgumentException("manager and store are required");
        this.store = store;
        this.acl = acl;
    }

    /** Evaluates an onchange request and returns a result dict filtered by field ACL. */
    public Map<String, Object> evaluate(Env env, String model, Map<String, Object> values,
                                        String fieldName, Map<String, Object> fieldOnchange)
            throws Exception {
        return new jodoo.core.orm.OnchangeService(store, acl)
                .evaluate(env, model, values, fieldName, fieldOnchange);
    }

    /** Evaluates the Odoo 20 canonical {@code onchange(ids, changes, fieldNames, fieldsSpec)}. */
    public Map<String, Object> evaluate(Env env, String model, java.util.List<Integer> ids,
                                        Map<String, Object> changes,
                                        java.util.List<String> fieldNames,
                                        Map<String, Object> fieldsSpec) throws Exception {
        return new jodoo.core.orm.OnchangeService(store, acl)
                .evaluate(env, model, ids, changes, fieldNames, fieldsSpec);
    }
}
