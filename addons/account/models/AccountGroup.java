package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Account code-prefix grouping (AC-002). */
public class AccountGroup extends Record<AccountGroup> {
    public static final String _name = "account.group";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<String> code_prefix = fields.Char().label("Code Prefix").required();
    public static final Field<Integer> parent_id = fields.Many2one(AccountGroup.class)
            .label("Parent Group");
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"name", "code_prefix"})
    public void _check_group() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("account group name is required");
        if (AccountModels.trimmed(get(code_prefix)).isEmpty())
            throw new IllegalArgumentException("account group code_prefix is required");
    }
}
