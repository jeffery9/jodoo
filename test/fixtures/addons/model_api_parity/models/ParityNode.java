package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityNode extends Record<ParityNode> {
    public static final String _name = "parity.node";
    public static final String _description = "Parity hierarchy node";
    public static final boolean _parent_store = true;
    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> parent_id = fields.Many2one(ParityNode.class);
}
