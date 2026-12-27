package jodoo.core.bdd;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.Env;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.test.Fixtures;
import jodoo.core.http.RegistryPresets;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared runtime builders and record helpers for Gherkin BDD scenario tests. */
public final class BddSupport {
    private BddSupport() {}

    static Fixtures.Runtime base() throws Exception { return Fixtures.base(); }

    static Fixtures.Runtime meta() throws Exception {
        RegistryManager mgr = RegistryPresets.withMetaModels(Fixtures.baseModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)); // projects declarations into ir.model* records
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    static Fixtures.Runtime ir() {
        RegistryManager mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    static Env irEnv(Fixtures.Runtime r) { return new Env(r.reg(), r.store()); }

    static int irView(Env env, String name, String model, String type, String arch) throws Exception {
        return IrAdmin.validateAndCreate(env, IrDefs.IR_UI_VIEW,
                Map.of("name", name, "model", model, "type", type, "arch", arch, "mode", "primary"));
    }

    static int irMenu(Env env, String name, Integer parentId, String action) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        if (parentId != null) vals.put("parent_id", parentId);
        if (action != null) vals.put("action", action);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_UI_MENU, vals);
    }

    static int irActWindow(Env env, String name, String resModel, String viewMode,
                                   Integer viewId) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("res_model", resModel);
        vals.put("view_mode", viewMode);
        if (viewId != null) vals.put("view_id", viewId);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_ACT_WINDOW, vals);
    }

    static Map<String, Object> modelSpec(String model, String... nameTtypePairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("model", model);
        row.put("name", model);
        List<Map<String, Object>> fields = new java.util.ArrayList<>();
        for (int i = 0; i < nameTtypePairs.length; i += 2)
            fields.add(Map.of("name", nameTtypePairs[i], "ttype", nameTtypePairs[i + 1]));
        row.put("fields", fields);
        return row;
    }

    static void createMetaRecord(Fixtures.Runtime r, String model, Map<String, Object> vals)
            throws Exception {
        new MetaAdmin(r.mgr(), r.store(), jodoo.core.orm.EnvRecordOps.factory(r.mgr(), r.store()))
                .handleRpc(model, "create", List.of(vals), Map.of());
    }

    static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (model.equals(row.get("model"))) return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    static HttpResponse<String> post(HttpClient http, String base, String path, String body)
            throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static Fixtures.Runtime res() {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    static Env resEnv(Fixtures.Runtime r) { return new Env(r.reg(), r.store()); }

    static int resCreate(Env e, String model, Map<String, Object> vals) throws Exception {
        return ResAdmin.validateAndCreate(e, model, vals);
    }

    public static int resCurrency(Env e, String code, String symbol) throws Exception {
        return resCreate(e, ResDefs.RES_CURRENCY, Map.of("name", code, "symbol", symbol));
    }

    public static int resCompany(Env e, String name, int currency) throws Exception {
        return resCreate(e, ResDefs.RES_COMPANY, Map.of("name", name, "currency_id", currency));
    }

    public static int resGroup(Env e, String name, List<Integer> implied) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        if (implied != null) vals.put("implied_ids", implied);
        return resCreate(e, ResDefs.RES_GROUPS, vals);
    }

    public static int resUser(Env e, String login, String name, int company, List<Integer> groups)
            throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("login", login);
        vals.put("name", name);
        vals.put("company_id", company);
        vals.put("company_ids", List.of(company));
        if (groups != null) vals.put("group_ids", groups);
        return resCreate(e, ResDefs.RES_USERS, vals);
    }
}
