package jodoo.addons.hr.models;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;

import java.util.List;

/**
 * Odoo-style {@code hr} addon backend: organization unit tree, employees with
 * an optional {@code res.users} bridge and assignment history. All writes go
 * through the caller's {@link Env}.
 */
public final class HrDefs {
    public static final String ORG_UNIT = "hr.org.unit";
    public static final String EMPLOYEE = "hr.employee";
    public static final String ASSIGNMENT = "hr.org.assignment";

    private HrDefs() {}

    public static List<ModelDef> defs() {
        return List.of(orgUnit(), employee(), assignment());
    }

    private static Object arg(Object[] args, int index) {
        return args != null && args.length > index ? args[index] : null;
    }

    private static int firstId(List<Integer> ids) {
        return ids == null || ids.isEmpty() ? 0 : ids.get(0);
    }

    private static int intArg(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw == null) return 0;
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String strArg(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static ModelDef orgUnit() {
        return ModelDef.define("hr", ORG_UNIT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).ondelete("set_null").build())
                .field(FieldDef.of("manager_id", FieldType.MANY2ONE)
                        .comodel(EMPLOYEE).ondelete("set_null").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("note", FieldType.TEXT).build())
                .method("action_archive", (c, a) -> HrOrgService.archiveUnit(
                        Env.of(c.env), firstId(c.ids)))
                .method("action_activate", (c, a) -> HrOrgService.activateUnit(
                        Env.of(c.env), firstId(c.ids)))
                .method("action_reparent", (c, a) -> HrOrgService.reparent(
                        Env.of(c.env), firstId(c.ids), arg(a, 0)))
                .method("action_set_manager", (c, a) -> HrOrgService.setUnitManager(
                        Env.of(c.env), firstId(c.ids), intArg(arg(a, 0))))
                .build();
    }

    private static ModelDef employee() {
        return ModelDef.define("hr", EMPLOYEE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("employee_no", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("set_null").build())
                .field(FieldDef.of("unit_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).ondelete("set_null").build())
                .field(FieldDef.of("manager_id", FieldType.MANY2ONE)
                        .comodel(EMPLOYEE).ondelete("set_null").build())
                .field(FieldDef.of("job_title", FieldType.CHAR).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .method("action_transfer", (c, a) -> HrOrgService.transfer(
                        Env.of(c.env), firstId(c.ids), intArg(arg(a, 0)),
                        strArg(arg(a, 1)), strArg(arg(a, 2))))
                .method("action_archive", (c, a) -> HrOrgService.archiveEmployee(
                        Env.of(c.env), firstId(c.ids)))
                .build();
    }

    private static ModelDef assignment() {
        return ModelDef.define("hr", ASSIGNMENT)
                .recName("state")
                .field(FieldDef.of("employee_id", FieldType.MANY2ONE)
                        .comodel(EMPLOYEE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("unit_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("role", FieldType.SELECTION)
                        .selection("member", "manager")
                        .required(true).defaultValue("member").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("active", "ended")
                        .required(true).defaultValue("active").build())
                .field(FieldDef.of("started_on", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("ended_on", FieldType.CHAR).build())
                .field(FieldDef.of("reason", FieldType.TEXT).build())
                .method("action_end", (c, a) -> HrOrgService.endAssignment(
                        Env.of(c.env), firstId(c.ids), strArg(arg(a, 0))))
                .build();
    }
}
