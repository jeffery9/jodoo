package jodoo.addons.model_api_meth_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.model.ondelete;
import jodoo.core.orm.Record;

public class ParityMeth extends Record<ParityMeth> {
    public static final String _name = "parity.meth";
    public static final Field<String> name = fields.Char();

    public static int guardCalls;
    public static int uninstallGuardCalls;

    @ondelete(at_uninstall = false)
    public void _unlink_except_locked() {
        guardCalls++;
        for (ParityMeth rec : this)
            if ("locked".equals(rec.get(name)))
                throw new IllegalArgumentException("cannot unlink locked " + rec.id());
    }

    @ondelete(at_uninstall = true)
    public void _unlink_if_blocking() {
        uninstallGuardCalls++;
        for (ParityMeth rec : this)
            if ("blocking".equals(rec.get(name)))
                throw new IllegalArgumentException("cannot unlink blocking " + rec.id());
    }
}
