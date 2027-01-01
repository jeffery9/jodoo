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
}
