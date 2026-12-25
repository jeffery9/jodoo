package jodoo.core.bdd;

import jodoo.core.ir.ActionService;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/ir_actions.feature. */
public class IrActionsBddTest {
    @Test("Given an act_window with a form view binding; when I compute views; then explicit binding precedes view_mode")
    public void irActionsViewIdsPrecedence() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int f1 = irView(e, "F1", "res.partner", "form", "<form><sheet/></form>");
        int act = irActWindow(e, "A1", "res.partner", "list,form", null);
        IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW,
                Map.of("act_window_id", act, "view_id", f1, "view_mode", "form", "sequence", 10));
        eq(ActionService.views(e, act), List.of(List.of(f1, "form"), Arrays.asList(null, "list")));
    }

    @Test("Given an act_window with view_id; when I compute views; then view_id's mode is first")
    public void irActionsViewIdFirst() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int f1 = irView(e, "F1", "res.partner", "form", "<form><sheet/></form>");
        int act = irActWindow(e, "A1", "res.partner", "list,form", f1);
        eq(ActionService.views(e, act), List.of(List.of(f1, "form"), Arrays.asList(null, "list")));
    }

    @Test("Given an act_window with an xmlid; when I resolve the action; then the descriptor carries res_model")
    public void irActionsResolveXmlid() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int act = irActWindow(e, "A1", "res.partner", "list,form", null);
        XmlIds.register(e, "base.action_partner", IrDefs.IR_ACTIONS_ACT_WINDOW, act, false);
        Map<String, Object> desc = ActionService.resolve(e, "base.action_partner");
        eq(desc.get("type"), "ir.actions.act_window");
        eq(desc.get("res_model"), "res.partner");
    }

    @Test("Given an IR-enabled runtime; when I create duplicate or unknown view_mode; then validation fails")
    public void irActionsRejectBadViewMode() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> irActWindow(e, "Bad", "res.partner", "form, form", null))
                .getMessage().contains("view_mode"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> irActWindow(e, "Bad", "res.partner", "bogus", null))
                .getMessage().contains("view_mode"));
    }

    @Test("Given an act_window with a view binding; when I unlink the action; then bindings cascade")
    public void irActionsCascadeBindings() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int f1 = irView(e, "F1", "res.partner", "form", "<form><sheet/></form>");
        int act = irActWindow(e, "A1", "res.partner", "list,form", null);
        IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW,
                Map.of("act_window_id", act, "view_id", f1, "view_mode", "form"));
        e.unlink(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(act));
        size(e.searchRead(IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW, List.of(), List.of()), 0);
    }

    @Test("Given an IR-enabled runtime; when I create act_url, client, server and report actions; then all are queryable")
    public void irActionsFamily() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int meta = 0;
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if ("res.partner".equals(row.get("model"))) meta = ((Number) row.get("id")).intValue();
        int url = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_ACT_URL,
                Map.of("name", "Login", "url", "/web/login"));
        int client = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Home", "tag", "web.home"));
        int server = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_SERVER,
                Map.of("name", "Archive", "model_id", meta, "state", "code",
                        "code", "partner.archive"));
        int report = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_REPORT,
                Map.of("name", "PDF", "model", "res.partner", "report_name", "base.partner"));
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_ACT_URL, url).get("url"), "/web/login");
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_CLIENT, client).get("tag"), "web.home");
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_SERVER, server).get("model_name"), "res.partner");
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_REPORT, report).get("report_name"), "base.partner");
    }

    @Test("Given an ir.actions.client with context, params and target; when I create and validate it; then the descriptor exposes a dict and hostile values are rejected")
    public void irActionsClientDictAndValidation() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int meta = 0;
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if ("res.partner".equals(row.get("model"))) meta = ((Number) row.get("id")).intValue();
        int client = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Dashboard", "tag", "web.dashboard", "target", "fullscreen",
                        "res_model", "res.partner", "context", "{\"active_test\": false}",
                        "params", Map.of("panel", "sales"),
                        "binding_model_id", meta, "binding_type", "action"));
        Map<String, Object> desc = ActionService.descriptor(e, IrDefs.IR_ACTIONS_CLIENT, client);
        eq(desc.get("type"), "ir.actions.client");
        eq(desc.get("tag"), "web.dashboard");
        eq(desc.get("target"), "fullscreen");
        eq(desc.get("res_model"), "res.partner");
        eq(desc.get("context"), "{\"active_test\": false}");
        eq(desc.get("params"), Map.of("panel", "sales"));
        eq(ActionService.bindings(e, "res.partner", "action").size(), 1);

        for (String badTag : List.of("", "   ", "__proto__", "<script>", "a".repeat(129))) {
            String label = badTag;
            isTrue(throwsOf(IllegalArgumentException.class,
                    () -> IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                            Map.of("name", "Bad", "tag", label)))
                    .getMessage().contains("tag"), "must reject tag: " + label);
        }
        for (String badPayload : List.of("[]", "{bad", "x".repeat(16385))) {
            String label = badPayload;
            isTrue(throwsOf(IllegalArgumentException.class,
                    () -> IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                            Map.of("name", "Bad", "tag", "web.dashboard", "params", label)))
                    .getMessage().contains("params"), "must reject params");
        }
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                        Map.of("name", "Bad", "tag", "web.dashboard", "context", "[]")))
                .getMessage().contains("context"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                        Map.of("name", "Bad", "tag", "web.dashboard", "res_model", "no.such.model")))
                .getMessage().contains("res_model"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> IrAdmin.validateAndWrite(e, IrDefs.IR_ACTIONS_CLIENT, List.of(client),
                        Map.of("tag", "__bad__"))).getMessage().contains("tag"));
        IrAdmin.validateAndWrite(e, IrDefs.IR_ACTIONS_CLIENT, List.of(client),
                Map.of("params", Map.of("panel", "inventory")));
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_CLIENT, client).get("params"),
                Map.of("panel", "inventory"));
    }

    @Test("Given an ir.actions.client with xmlid and path; when I resolve it; then the webclient receives a structured descriptor")
    public void irActionsClientLoadsByXmlidAndPath() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int client = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Client Home", "tag", "web.home", "path", "client_home",
                        "params", "{\"welcome\": true}"));
        XmlIds.register(e, "base.action_client_home", IrDefs.IR_ACTIONS_CLIENT, client, false);
        Map<String, Object> byXmlid = ActionService.resolve(e, "base.action_client_home");
        eq(byXmlid.get("tag"), "web.home");
        eq(byXmlid.get("params"), Map.of("welcome", true));
        eq(byXmlid.get("xmlid"), "base.action_client_home");
    }
}
