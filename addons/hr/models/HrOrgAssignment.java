package jodoo.addons.hr.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Employee assignment history declared through the JDM developer model API. */
public class HrOrgAssignment extends Record<HrOrgAssignment> {
    public static final String _name = "hr.org.assignment";
    public static final String _rec_name = "state";

    public static final Field<Integer> employee_id = fields.Many2one(HrEmployee.class)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> unit_id = fields.Many2one(HrOrgUnit.class)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<String> role = fields.Selection("member", "manager")
            .required().defaultValue("member");
    public static final Field<String> state = fields.Selection("active", "ended")
            .required().defaultValue("active");
    public static final Field<String> started_on = fields.Char().required();
    public static final Field<String> ended_on = fields.Char();
    public static final Field<String> reason = fields.Text();

    public boolean action_end(Object reason) throws Exception {
        return HrOrgService.endAssignment(env(), HrModels.firstId(ids()), HrModels.strArg(reason));
    }
}
