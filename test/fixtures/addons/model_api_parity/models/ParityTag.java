package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

public class ParityTag extends Record<ParityTag> {
    public static final String _name = "parity.tag";
    public static final Field<String> name = fields.Char().required();
    public static final Field<List<Integer>> item_ids =
            fields.Many2many(ParityItem.class).inverse("tag_ids");
}
