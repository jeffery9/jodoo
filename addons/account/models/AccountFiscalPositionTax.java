package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Source to destination tax/account mapping inside a fiscal position (AC-013). */
public class AccountFiscalPositionTax extends Record<AccountFiscalPositionTax> {
    public static final String _name = "account.fiscal.position.tax";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Label");
    public static final Field<Integer> position_id = fields.Many2one(AccountFiscalPosition.class)
            .label("Fiscal Position").required();
    public static final Field<Integer> tax_src_id = fields.Many2one(AccountTax.class)
            .label("Source Tax");
    public static final Field<Integer> tax_dest_id = fields.Many2one(AccountTax.class)
            .label("Destination Tax");
    public static final Field<Integer> account_src_id = fields.Many2one(AccountAccount.class)
            .label("Source Account");
    public static final Field<Integer> account_dest_id = fields.Many2one(AccountAccount.class)
            .label("Destination Account");

    @Constraint({"position_id", "tax_src_id", "tax_dest_id"})
    public void _check_mapping() {
        Integer position = get(position_id);
        if (position == null || position <= 0)
            throw new IllegalArgumentException("fiscal position is required");
        Integer src = get(tax_src_id);
        Integer dst = get(tax_dest_id);
        Integer accountSrc = get(account_src_id);
        Integer accountDst = get(account_dest_id);
        if (src == null && dst == null && accountSrc == null && accountDst == null)
            throw new IllegalArgumentException("a fiscal position mapping needs a source or destination");
        if (src != null && src.equals(dst))
            throw new IllegalArgumentException("source and destination tax cannot be identical");
    }
}
