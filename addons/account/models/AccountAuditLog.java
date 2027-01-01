package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.List;

/** Immutable audit trail for accounting operations (§12.3). */
public class AccountAuditLog extends Record<AccountAuditLog> {
    public static final String _name = "account.audit.log";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Action").required();
    public static final Field<String> model = fields.Char().label("Model").required();
    public static final Field<Integer> res_id = fields.Integer().label("Record ID");
    public static final Field<Integer> actor_id = fields.Integer().label("Actor User ID");
    public static final Field<String> detail = fields.Text().label("Detail");
    public static final Field<String> created_at = fields.Char().label("Timestamp");
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company");

    @Constraint({"name", "model"})
    public void _check_audit() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("audit action is required");
        if (AccountModels.trimmed(get(model)).isEmpty())
            throw new IllegalArgumentException("audit model is required");
    }

    /** Audit entries cannot be removed by ordinary users. */
    public boolean unlink(List<Integer> ids) throws Exception {
        if (env().uid != Env.SUPERUSER_ID)
            throw new IllegalArgumentException("audit entries cannot be deleted");
        return Boolean.TRUE.equals(invokeSuper(ids));
    }
}
