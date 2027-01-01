package jodoo.core.bdd;

import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ViewService;
import jodoo.core.orm.Env;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/ir_ui_view.feature. */
public class IrUiViewBddTest {
    @Test("Given two form views with priorities 16 and 8; when I ask for the default form view; then V2 wins")
    public void irUiViewDefaultPriority() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        irView(e, "V1", "res.partner", "form", "<form><field name='name'/></form>");
        int v2 = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "model", "res.partner", "type", "form",
                        "arch", "<form><field name='email'/></form>", "priority", 8, "mode", "primary"));
        eq(ViewService.defaultView(e, "res.partner", "form"), v2);
        eq(ViewService.getView(e, "res.partner", "form", null).get("id"), v2);
    }

    @Test("Given a base form view and an xpath inside extension; when I combine; then the arch contains both fields in order")
    public void irUiViewXpathInside() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int v1 = irView(e, "V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "inherit_id", v1, "arch",
                        "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        eq(e.read(IrDefs.IR_UI_VIEW, v2, "mode"), "extension");
        String arch = ViewService.combinedArch(e, v1);
        isTrue(arch.indexOf("name") < arch.indexOf("email"), arch);
    }

    @Test("Given attributes and replace extensions; when I combine; then required is set and sheet is replaced")
    public void irUiViewXpathAttributesAndReplace() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int v1 = irView(e, "V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "inherit_id", v1, "priority", 8,
                        "arch", "<xpath expr='//sheet' position='replace'>"
                                + "<group><field name='name'/></group></xpath>"));
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V3", "inherit_id", v1, "priority", 16,
                        "arch", "<xpath expr='//field[@name=\"name\"]' position='attributes'>"
                                + "<attribute name='required' value='1'/></xpath>"));
        String arch = ViewService.combinedArch(e, v1);
        isTrue(arch.contains("required=\"1\""), arch);
        isFalse(arch.contains("<sheet"), arch);
    }

    @Test("Given an inactive extension view; when I combine the base arch; then its specs are skipped")
    public void irUiViewInactiveExtension() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int v1 = irView(e, "V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "inherit_id", v1, "active", false,
                        "arch", "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        eq(e.read(IrDefs.IR_UI_VIEW, v2, "active"), false);
        String arch = ViewService.combinedArch(e, v1);
        isTrue(arch.contains("name") && !arch.contains("email"), arch);
    }

    @Test("Given a form view with button_box and a stat button inside extension; when I combine; then the stat button and statinfo field are injected")
    public void irUiViewButtonBoxInside() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int v1 = irView(e, "V1", "res.partner", "form",
                "<form><div name='button_box' class='oe_button_box'/><field name='name'/></form>");
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "inherit_id", v1,
                        "arch", "<div name='button_box' position='inside'>"
                                + "<button class='oe_stat_button o_res_partner_tip_opp' type='object'"
                                + " name='action_view_opportunity' icon='fa-star'"
                                + " groups='sales_team.group_sale_salesman'"
                                + " context=\"{'default_partner_id': active_id, 'default_type':'opportunity'}\">"
                                + "<field string='Opportunities' name='opportunity_count' widget='statinfo'/>"
                                + "</button></div>"));
        String arch = ViewService.combinedArch(e, v1);
        isTrue(arch.contains("oe_stat_button") && arch.contains("action_view_opportunity"), arch);
        isTrue(arch.contains("widget=\"statinfo\"") && arch.contains("Opportunities"), arch);
        isTrue(arch.contains("groups=\"sales_team.group_sale_salesman\""), arch);
        isTrue(arch.contains("default_partner_id"), arch);
        Object ir = ViewService.getView(e, "res.partner", "form", null).get("ir");
        isTrue(ir != null && String.valueOf(ir).contains("statinfo"), "compiled ir must keep statinfo");
    }

    @Test("Given a base view; when I create malformed arch or a self-inheriting view; then both are rejected")
    public void irUiViewInvalidArchAndCycle() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_VIEW, Map.of("name", "Bad", "type", "form", "arch", "<form><sheet>")))
                .getMessage().contains("arch"));
        int v1 = irView(e, "V1", "res.partner", "form", "<form><sheet/></form>");
        Throwable err = throwsOf(IllegalArgumentException.class, () -> {
            int id = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                    Map.of("name", "Self", "inherit_id", v1,
                            "arch", "<xpath expr='//sheet' position='inside'><field name='name'/></xpath>"));
            IrAdmin.validateAndWrite(e, IrDefs.IR_UI_VIEW, List.of(id), Map.of("inherit_id", id));
        });
        isTrue(err.getMessage().contains("cyclic"));
    }

    @Test("Given root, parent and child extension views; when I combine; then specs are applied ancestor-to-descendant FIFO so the child sees the parent's inserted node")
    public void irUiViewInheritanceIsAncestorToDescendantFifo() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int root = irView(e, "Root", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int parent = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "Parent", "inherit_id", root, "priority", 16,
                        "arch", "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "Child", "inherit_id", parent, "priority", 1,
                        "arch", "<xpath expr='//field[@name=\"email\"]' position='attributes'>"
                                + "<attribute name='required' value='1'/></xpath>"));
        String arch = ViewService.combinedArch(e, root);
        isTrue(arch.indexOf("name=\"email\"") < arch.indexOf("required=\"1\""), arch);
        isTrue(arch.contains("required=\"1\""), arch);
    }

    @Test("Given a data wrapper with FIFO specs and replace outer or inner; when I combine; then $0 substitution and root replacement follow Odoo 20 semantics")
    public void irUiViewDataFifoAndReplaceModes() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int root = irView(e, "Root", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "Wrap", "inherit_id", root, "priority", 1,
                        "arch", "<data>"
                                + "<xpath expr='//sheet' position='replace' mode='outer'>"
                                + "<group class='wrapped'>$0</group></xpath>"
                                + "<field name='name' position='after'><field name='email'/></field>"
                                + "</data>"));
        String arch = ViewService.combinedArch(e, root);
        isTrue(arch.contains("class=\"wrapped\""), arch);
        isTrue(arch.contains("<sheet"), arch);
        isTrue(arch.contains("name=\"email\""), arch);

        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "Inner", "inherit_id", root, "priority", 16,
                        "arch", "<xpath expr='//sheet' position='replace' mode='inner'>"
                                + "<field name='phone'/></xpath>"));
        String inner = ViewService.combinedArch(e, root);
        isTrue(inner.contains("<sheet") && inner.contains("name=\"phone\"")
                && !inner.contains("name=\"name\""), inner);
    }

    @Test("Given a move spec and attribute add/remove with and or and comma separators; when I combine; then composition follows Odoo 20 rules")
    public void irUiViewMoveAndAttributeSeparators() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int root = irView(e, "Root", "res.partner", "form",
                "<form><sheet><field name='name' class='a b' required='1'/>"
                        + "<field name='email'/><field name='phone'/></sheet></form>");
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "Attrs", "inherit_id", root,
                        "arch", "<xpath expr='//field[@name=\"name\"]' position='attributes'>"
                                + "<attribute name='class' add='c' remove='b'/>"
                                + "<attribute name='required' add='invisible' separator='or'/>"
                                + "<attribute name='decoration-danger' add=\"state == 'blocked'\" separator='and'/>"
                                + "</xpath>"));
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "Move", "inherit_id", root, "priority", 8,
                        "arch", "<data><field name='email' position='move'/>"
                                + "<field name='name'/></data>"));
        String arch = ViewService.combinedArch(e, root);
        isTrue(arch.contains("class=\"a,c\""), arch);
        isTrue(arch.contains("required=\"(1) or (invisible)\""), arch);
        isTrue(arch.contains("decoration-danger=\"state == 'blocked'\""), arch);
        isTrue(arch.indexOf("name=\"email\"") < arch.indexOf("name=\"name\""), arch);
    }

    @Test("Given invalid inheritance specs; when I validate or combine; then missing locators, invalid xpath, bad separator and unknown position fail explicitly")
    public void irUiViewInheritanceValidationErrors() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int root = irView(e, "Root", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_VIEW, Map.of("name", "Missing", "inherit_id", root,
                        "arch", "<xpath expr='//field[@name=\"nope\"]' position='inside'>"
                                + "<field name='x'/></xpath>")))
                .getMessage().contains("locator"), "missing locator must fail");
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_VIEW, Map.of("name", "NoExpr", "inherit_id", root,
                        "arch", "<xpath position='inside'><field name='x'/></xpath>")))
                .getMessage().contains("expr"), "xpath without expr must fail");
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_VIEW, Map.of("name", "BadSep", "inherit_id", root,
                        "arch", "<xpath expr='//field' position='attributes'>"
                                + "<attribute name='required' add='1' separator='xor'/></xpath>")))
                .getMessage().contains("separator"), "invalid separator must fail");
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_VIEW, Map.of("name", "BadPos", "inherit_id", root,
                        "arch", "<xpath expr='//field' position='teleport'/>")))
                .getMessage().contains("position"), "invalid position must fail");
    }
}
