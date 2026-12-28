package jodoo.addons.model_api_parity_ext.models;

import jodoo.addons.model_api_parity.models.ParityOnchangeTyped;
import jodoo.core.orm.Record;

public class ParityOnchangeTypedExt extends Record<ParityOnchangeTypedExt> {
    public static final String _inherit = "parity.onchange_typed";
    public static int extCalls;

    public void _onchange_b() throws Exception {
        extCalls++;
        invokeSuper();
        set(ParityOnchangeTyped.note, get(ParityOnchangeTyped.note) + ":ext");
    }
}
