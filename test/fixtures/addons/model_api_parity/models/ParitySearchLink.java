package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParitySearchLink extends Record<ParitySearchLink> {
    public static final String _name = "parity.search_link";
    public static final String _description = "Parity relation domain check model";
    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> searchable_id = fields.Many2one(ParitySearchable.class);
}
