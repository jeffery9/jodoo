package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Tax or accounting lock date window (AC-009). */
public class AccountLockDate extends Record<AccountLockDate> {
    public static final String _name = "account.lock.date";
    public static final String _rec_name = "name";

    public static final List<String> KINDS = List.of("tax", "accounting");

    public static final Field<String> name = fields.Char().label("Lock Date Name").required();
    public static final Field<String> kind = fields.Selection(KINDS.toArray(String[]::new))
            .label("Lock Kind").required();
    public static final Field<String> date_start = fields.Date().label("Start Date");
    public static final Field<String> date_end = fields.Date().label("Lock Date").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);
    public static final Field<String> note = fields.Text().label("Note");

    @Constraint({"name", "kind", "date_start", "date_end"})
    public void _check_lock_date() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("lock date name is required");
        if (!KINDS.contains(get(kind)))
            throw new IllegalArgumentException("invalid lock kind: " + get(kind));
        String end = AccountModels.requiredDate(get(date_end), "date_end");
        String start = get(date_start);
        if (start != null && !AccountModels.trimmed(start).isEmpty()) {
            String from = AccountModels.requiredDate(start, "date_start");
            if (from.compareTo(end) > 0)
                throw new IllegalArgumentException("date_start cannot be after date_end");
        }
    }
}
