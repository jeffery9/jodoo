package jodoo.addons.hr.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Organization unit tree declared through the JDM developer model API. */
public class HrOrgUnit extends Record<HrOrgUnit> {
    public static final String _name = "hr.org.unit";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().required();
    public static final Field<String> code = fields.Char().required();
    public static final Field<Integer> parent_id = fields.Many2one(HrOrgUnit.class)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<List<Integer>> child_ids = fields.One2many(HrOrgUnit.class, "parent_id");
    public static final Field<Integer> manager_id = fields.Many2one(HrEmployee.class)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Boolean> active = fields.Boolean().defaultValue(true);
    public static final Field<String> note = fields.Text();

    public boolean action_archive() throws Exception {
        return HrOrgService.archiveUnit(env(), firstId());
    }

    public boolean action_activate() throws Exception {
        return HrOrgService.activateUnit(env(), firstId());
    }

    public boolean action_reparent(Object parentId) throws Exception {
        return HrOrgService.reparent(env(), firstId(), parentId);
    }

    public boolean action_set_manager(Object employeeId) throws Exception {
        return HrOrgService.setUnitManager(env(), firstId(), HrModels.intArg(employeeId));
    }

    private int firstId() {
        return HrModels.firstId(ids());
    }
}
