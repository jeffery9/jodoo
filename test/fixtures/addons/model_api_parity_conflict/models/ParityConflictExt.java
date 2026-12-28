package jodoo.addons.model_api_parity_conflict.models;

import jodoo.core.orm.Record;

public class ParityConflictExt extends Record<ParityConflictExt> {
    public static final String _inherit = "parity.extendable";
    public static final String _rec_name = "name";
    public static final String _description = "Conflicting description";
    public static final String _order = "name desc";
}
