package jodoo.addons.model_api_parity.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.List;

public class ParityHolder extends Record<ParityHolder> {
    public static final String _name = "parity.holder";
    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> category_id = fields.Many2one(ParityCategory.class)
            .ondelete(OnDelete.SET_DEFAULT).defaultMethod("_default_category");
    public static final Field<String> category_name =
            fields.Char().computeMethod("_compute_category_name", "category_id");

    public static Integer _default_category(Env env) {
        List<Integer> found = env.sudo().search("parity.category",
                List.of(List.of("kind", "=", "keep")));
        return found.isEmpty() ? null : found.get(0);
    }

    public String _compute_category_name() {
        Integer cid = get(category_id);
        if (cid == null) return "none";
        ParityCategory cat = getMany2one(category_id);
        return cat == null ? "none" : cat.get(ParityCategory.name);
    }
}
