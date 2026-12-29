package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityCustomParent extends Record<ParityCustomParent> {
    public static final String _name = "parity.tree";
    public static final String _description = "Parity hierarchy with explicit parent field";
    public static final boolean _parent_store = true;
    public static final String _parent_name = "parent_node_id";
    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> parent_node_id = fields.Many2one(ParityCustomParent.class);
}
