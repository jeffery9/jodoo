package jodoo.core.bdd;

import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.ir.AclService;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ServerActionContext;
import jodoo.core.ir.ServerActionHandler;
import jodoo.core.ir.ServerActionService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.http.RegistryPresets;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/server_action.feature. */
public class ServerActionBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;
    private Map<String, ServerActionHandler> handlers;

    @Before
    public void setup() throws Exception {
        mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        handlers = new LinkedHashMap<>();
        handlers.put("test.archive_partner", ctx -> {
            if (ctx.ids().isEmpty()) return 0;
            ctx.env().write("res.partner", ctx.ids(), Map.of("active", false));
            return ctx.ids().size();
        });
        handlers.put("test.flag_partner", ctx -> {
            ctx.env().write("res.partner", ctx.ids(), Map.of("vip", true));
            return ctx.ids().size();
        });
        handlers.put("test.open_partners", ctx -> Map.of(
                "type", "ir.actions.act_window", "res_model", "res.partner",
                "view_mode", "list,form", "name", "Partners"));
        mgr.setServerActionHandlers(handlers);
        env = new Env(mgr.current(), store);
    }

    private int serverAction(String name, String state, Map<String, Object> extra) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("state", state);
        vals.put("model_id", modelId(env, "res.partner"));
        if (state.equals("object") && !extra.containsKey("model_id"))
            vals.put("model_id", modelId(env, "sale.order"));
        vals.putAll(extra);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_SERVER, vals);
    }

    private int codeAction(String name, String code) throws Exception {
        return serverAction(name, "code", Map.of("code", code));
    }

    private int partner(String name) throws Exception {
        return env.create("res.partner", Map.of("name", name));
    }

    private int partnerId(String name) {
        for (Map<String, Object> row : env.searchRead("res.partner", List.of(), List.of("id", "name")))
            if (name.equals(row.get("name"))) return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing partner: " + name);
    }

    private Object execute(int actionId, String activeModel, List<Integer> ids) throws Exception {
        Map<String, Object> ctx = new LinkedHashMap<>();
        if (activeModel != null) ctx.put("active_model", activeModel);
        if (ids != null) ctx.put("active_ids", ids);
        return ServerActionService.execute(new Env(mgr.current(), store), actionId, ctx);
    }

    @Test("Given a code server action; when I execute it on active records; then the Java handler runs")
    public void codeHandlerExecution() throws Exception {
        int action = serverAction("Archive", "code", Map.of("code", "test.archive_partner"));
        int alice = partner("Alice");
        Object result = execute(action, "res.partner", List.of(alice));
        eq(result, 1);
        eq(env.read("res.partner", alice, "active"), false);
    }

    @Test("Given an object server action; when I execute it; then the compiled model method runs")
    public void objectMethodExecution() throws Exception {
        int action = serverAction("Confirm", "object", Map.of("method", "action_confirm"));
        int order = env.create("sale.order", Map.of("name", "SO1", "state", "draft"));
        eq(execute(action, "sale.order", List.of(order)), "confirmed+");
        eq(env.read("sale.order", order, "state"), "confirmed");
    }

    @Test("Given a formula server action; when I execute it; then the safe expression is evaluated")
    public void formulaEvaluation() throws Exception {
        int action = serverAction("Is VIP", "formula", Map.of("value", "vip"));
        int bob = env.create("res.partner", Map.of("name", "Bob", "vip", true));
        eq(execute(action, "res.partner", List.of(bob)), true);
    }

    @Test("Given a multi server action; when I execute it; then child actions run in sequence")
    public void multiChildChain() throws Exception {
        int archive = serverAction("Archive", "code", Map.of("code", "test.archive_partner"));
        int flag = serverAction("Flag", "code", Map.of("code", "test.flag_partner"));
        int chain = serverAction("Chain", "multi", Map.of("child_ids", List.of(archive, flag)));
        int cara = partner("Cara");
        eq(execute(chain, "res.partner", List.of(cara)), 1);
        eq(env.read("res.partner", cara, "active"), false);
        eq(env.read("res.partner", cara, "vip"), true);
    }

    @Test("Given a code server action returning an action descriptor; when I execute it; then the descriptor is returned")
    public void returnedActionDescriptor() throws Exception {
        int action = serverAction("Open Partners", "code", Map.of("code", "test.open_partners"));
        Object result = execute(action, null, List.of());
        isTrue(result instanceof Map<?, ?> m && "ir.actions.act_window".equals(m.get("type"))
                && "res.partner".equals(m.get("res_model")), "expected act_window descriptor");
    }

    @Test("Given the project addon; when I install and uninstall it; then its compiled handler is published and withdrawn")
    public void addonHandlerLifecycle() throws Exception {
        RegistryManager addonMgr = RegistryPresets.withResModels(
                jodoo.core.worker.WorkerDefs.defs());
        Store addonStore = new MemoryStore();
        new MetaAdmin(addonMgr, addonStore, jodoo.core.orm.EnvRecordOps.factory(addonMgr, addonStore));
        ModuleManager modules = new ModuleManager(addonMgr, addonStore);
        new ModuleMetaAdmin(addonMgr, addonStore, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("project");
        isTrue(addonMgr.current().serverActions.containsKey("project.archive_done"),
                "installed addon must publish compiled handler");
        modules.uninstall("project");
        isTrue(!addonMgr.current().serverActions.containsKey("project.archive_done"),
                "uninstalled addon must withdraw compiled handler");
        Env addonEnv = new Env(addonMgr.current(), addonStore);
        int action = IrAdmin.validateAndCreate(addonEnv, IrDefs.IR_ACTIONS_SERVER,
                Map.of("name", "Demo Archive", "state", "code", "code", "project.archive_done",
                        "model_id", modelId(addonEnv, "res.partner")));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ServerActionService.execute(addonEnv, action, Map.of()))
                .getMessage().contains("unknown server action handler"));
    }

    @Test("Given invalid server action definitions; when I create them; then validation rejects them")
    public void validationRejectsMalformedActions() throws Exception {
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> serverAction("Blank Code", "code", Map.of("code", "  ")))
                .getMessage().contains("code"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> serverAction("Blank Method", "object", Map.of("method", "")))
                .getMessage().contains("method"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> serverAction("Bad Formula", "formula", Map.of("value", "1 +")))
                .getMessage().contains("formula"));
        int leaf = serverAction("Leaf", "code", Map.of("code", "test.flag_partner"));
        int chain = serverAction("Cycle", "multi", Map.of("child_ids", List.of(leaf)));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> IrAdmin.validateAndWrite(env, IrDefs.IR_ACTIONS_SERVER,
                        List.of(chain), Map.of("child_ids", List.of(chain))))
                .getMessage().contains("cycle"));
        eq(jodoo.core.expr.Values.idsOf(env.read(IrDefs.IR_ACTIONS_SERVER, chain, "child_ids")),
                List.of(leaf));
    }

    @Test("Given unsupported or missing handler actions; when I execute them; then records stay unchanged")
    public void unsupportedAndMissingHandlers() throws Exception {
        int email = serverAction("Unsupported Email", "email", Map.of());
        int missing = serverAction("Missing Handler", "code", Map.of("code", "test.absent"));
        int dave = partner("Dave");
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> execute(email, "res.partner", List.of(dave)))
                .getMessage().contains("not supported"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> execute(missing, "res.partner", List.of(dave)))
                .getMessage().contains("unknown server action handler"));
        eq(env.read("res.partner", dave, "active"), true);
    }

    @Test("Given a restricted user; when I execute a server action; then ACL denies the underlying write")
    public void accessControlEnforced() throws Exception {
        int action = serverAction("Archive", "code", Map.of("code", "test.archive_partner"));
        int eve = partner("Eve");
        AccessControl denyWrite = new AccessControl() {
            public void checkModel(Env e, String model, String mode) {
                if ("res.partner".equals(model) && "write".equals(mode))
                    throw new AccessError(model, mode, e.uid, List.of());
            }
            public void checkFields(Env e, String model, Collection<String> fields, String mode) {}
            public Set<String> visibleFields(Env e, String model) {
                return e.reg.model(model).fields.keySet();
            }
            public void checkRecords(Env e, String model, Collection<Integer> ids, String mode) {}
            public void checkCreate(Env e, String model, int id) {}
            public List<Object> ruleDomain(Env e, String model, String mode) { return List.of(); }
        };
        Env userEnv = env.withUser(2).withAcl(denyWrite);
        isTrue(throwsOf(AccessError.class,
                () -> ServerActionService.execute(userEnv, action,
                        Map.of("active_model", "res.partner", "active_ids", List.of(eve))))
                .getMessage().contains("Access denied"));
        eq(env.read("res.partner", eve, "active"), true);
    }

    private WebApp webApp() {
        ModuleManager modules = new ModuleManager(mgr, store);
        WebBackend.installAuto(modules);
        mgr.setServerActionHandlers(handlers);
        env = new Env(mgr.current(), store);
        return new WebApp(mgr, store, modules, null);
    }

    @Test("Given a server action; when I POST /web/action/run; then the handler executes and returns its result")
    public void httpActionRun() throws Exception {
        WebApp app = webApp();
        int action = serverAction("Archive", "code", Map.of("code", "test.archive_partner"));
        int frank = partner("Frank");
        String body = Json.stringify(Map.of("action_id", action,
                "active_model", "res.partner", "active_ids", List.of(frank)));
        WebApp.Response r = app.handle("POST", "/web/action/run", null, body);
        eq("status " + r.body(), r.status(), 200);
        eq(Json.parse(r.body()), false);
        eq(env.read("res.partner", frank, "active"), false);
    }


    @Test("Given a code server action returning an act_window descriptor; when I POST /web/action/run; then the response is a cleaned act_window descriptor with defaults and no envelope")
    @SuppressWarnings("unchecked")
    public void httpActionRunCleansDescriptors() throws Exception {
        WebApp app = webApp();
        int action = serverAction("Open Partners", "code", Map.of("code", "test.open_partners"));
        WebApp.Response r = app.handle("POST", "/web/action/run", null,
                Json.stringify(Map.of("action_id", action, "uid", 1)));
        eq("status " + r.body(), r.status(), 200);
        Map<String, Object> desc = Json.object(r.body());
        eq(desc.get("type"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(desc.get("name"), "Partners");
        eq(desc.get("res_model"), "res.partner");
        eq(desc.get("view_mode"), "list,form");
        eq(desc.get("target"), "current");
        eq(desc.get("context"), "{}");
        eq(desc.get("limit"), 80);
        eq(desc.get("mobile_view_mode"), "kanban");
        eq(desc.get("cache"), true);
        eq(desc.get("filter"), false);
        isTrue(desc.get("group_ids") instanceof java.util.List<?>
                && desc.get("embedded_action_ids") instanceof java.util.List<?>,
                "cleaned act_window descriptor must carry collection defaults");
        isTrue(desc.get("views") instanceof java.util.List<?>
                && ((java.util.List<?>) desc.get("views")).isEmpty(),
                "a descriptor without a stored act_window row defaults views to an empty list");
        isTrue(!desc.containsKey("result") && !desc.containsKey("generation"),
                "action/run must return the cleaned descriptor directly");
    }

    @Test("Given a multi-record selection with null active_id; when I POST /web/action/run; then the server action executes without failing")
    public void httpActionRunWithNullActiveId() throws Exception {
        WebApp app = webApp();
        int action = serverAction("Archive", "code", Map.of("code", "test.archive_partner"));
        int frank = partner("Frank");
        String body = "{\"action_id\":" + action
                + ",\"active_model\":\"res.partner\",\"active_ids\":[" + frank
                + "],\"active_id\":null,\"uid\":1}";
        WebApp.Response r = app.handle("POST", "/web/action/run", null, body);
        eq("status " + r.body(), r.status(), 200);
        eq(Json.parse(r.body()), false);
        eq(env.read("res.partner", frank, "active"), false);
    }

    @Test("Given a server action; when I request /web/action/load; then it is executable and the SDK runs it")
    public void webclientExecutesServerAction() throws Exception {
        WebApp app = webApp();
        int action = serverAction("Archive", "code", Map.of("code", "test.archive_partner"));
        WebApp.Response load = app.handle("GET", "/web/action/load",
                "action_model=" + IrDefs.IR_ACTIONS_SERVER + "&action_id=" + action, null);
        eq(load.status(), 200);
        eq(Json.object(load.body()).get("type"), IrDefs.IR_ACTIONS_SERVER);
        String sdk = app.handle("GET", "/web/sdk/action.js", null, null).body();
        isTrue(sdk.contains("/web/action/run"), "ActionManager must call /web/action/run");
        String rpc = app.handle("GET", "/web/sdk/rpc.js", null, null).body();
        isTrue(rpc.contains("runAction("), "RPCClient must expose runAction");
    }

    @Test("Given a conditional code block; when I execute it on a VIP partner; then the record is archived and logged")
    public void codeBlockConditional() throws Exception {
        int action = codeAction("Archive VIP", """
                # Archive active VIP records
                if record and record.vip:
                    record.write({'active': False})
                    return log('archived ' + str(record.id))
                return 'skipped'
                """);
        int grace = env.create("res.partner", Map.of("name", "Grace", "vip", true));
        Object result = execute(action, "res.partner", List.of(grace));
        isTrue(String.valueOf(result).startsWith("archived "), "expected log result: " + result);
        eq(env.read("res.partner", grace, "active"), false);
    }

    @Test("Given a for-loop code block; when I execute it; then searched records are updated and counted")
    public void codeBlockForLoop() throws Exception {
        int action = codeAction("Escalate", """
                tasks = model.search([['vip', '=', False]])
                for task in tasks:
                    task.write({'vip': True})
                return len(tasks)
                """);
        int heidi = partner("Heidi");
        int ivan = partner("Ivan");
        eq(execute(action, "res.partner", List.of(heidi)), 2);
        eq(env.read("res.partner", heidi, "vip"), true);
        eq(env.read("res.partner", ivan, "vip"), true);
    }

    @Test("Given a code block returning an action descriptor; when I execute it; then the descriptor is returned")
    public void codeBlockReturnsActionDescriptor() throws Exception {
        int action = codeAction("Open", """
                return {'type': 'ir.actions.act_window', 'res_model': 'res.partner',
                        'view_mode': 'list,form', 'name': 'Partners'}
                """);
        Object result = execute(action, null, List.of());
        isTrue(result instanceof Map<?, ?> m && "ir.actions.act_window".equals(m.get("type"))
                && "res.partner".equals(m.get("res_model")), "expected act_window descriptor");
    }

    @Test("Given syntax errors and runtime errors in code blocks; when I create or execute them; then they fail cleanly")
    public void codeBlockErrors() throws Exception {
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> codeAction("Invalid Indent", "if record:"))
                .getMessage().contains("server action code"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> codeAction("Unknown Var", "return unknown_name"))
                .getMessage().contains("server action code"));
        int action = codeAction("Bad Code", """
                if record.name == 'Judy':
                    return record.action('no_such_method')
                record.write({'active': False})
                """);
        int judy = partner("Judy");
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> execute(action, "res.partner", List.of(judy)))
                .getMessage().contains("has no method"));
        eq(env.read("res.partner", judy, "active"), true);
    }

    @Test("Given a restricted user; when I execute a code block; then ACL denies the underlying write")
    public void codeBlockAccessControl() throws Exception {
        int action = codeAction("Archive Code", "records.write({'active': False})");
        int karl = partner("Karl");
        AccessControl denyWrite = new AccessControl() {
            public void checkModel(Env e, String model, String mode) {
                if ("res.partner".equals(model) && "write".equals(mode))
                    throw new AccessError(model, mode, e.uid, List.of());
            }
            public void checkFields(Env e, String model, Collection<String> fields, String mode) {}
            public Set<String> visibleFields(Env e, String model) {
                return e.reg.model(model).fields.keySet();
            }
            public void checkRecords(Env e, String model, Collection<Integer> ids, String mode) {}
            public void checkCreate(Env e, String model, int id) {}
            public List<Object> ruleDomain(Env e, String model, String mode) { return List.of(); }
        };
        Env userEnv = env.withUser(2).withAcl(denyWrite);
        isTrue(throwsOf(AccessError.class,
                () -> ServerActionService.execute(userEnv, action,
                        Map.of("active_model", "res.partner", "active_ids", List.of(karl))))
                .getMessage().contains("Access denied"));
        eq(env.read("res.partner", karl, "active"), true);
    }

    @Test("Given an authored code block; when I POST /web/action/run; then the block executes and returns its result")
    public void httpCodeBlockRun() throws Exception {
        WebApp app = webApp();
        int action = codeAction("Archive Code", """
                records.write({'active': False})
                return len(records)
                """);
        int liam = partner("Liam");
        String body = Json.stringify(Map.of("action_id", action,
                "active_model", "res.partner", "active_ids", List.of(liam)));
        WebApp.Response r = app.handle("POST", "/web/action/run", null, body);
        eq("status " + r.body(), r.status(), 200);
        eq(Json.parse(r.body()), false);
        eq(env.read("res.partner", liam, "active"), false);
    }
}
