package jodoo.core.ir;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.meta.ModelDef;

import java.util.List;

/** R29: base.automation rules triggered by create/write/unlink inside Env. */
public final class AutomationDefs {
    public static final String MODEL = "base.automation";

    private AutomationDefs() {}

    public static List<ModelDef> defs() {
        return List.of(ModelDef.define("base", MODEL)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("model_id", FieldType.MANY2ONE)
                        .comodel(MetaModelDefs.IR_MODEL).required(true).ondelete("cascade").build())
                .field(FieldDef.of("trigger", FieldType.SELECTION)
                        .selection("on_create", "on_write", "on_create_or_write", "on_unlink")
                        .required(true).defaultValue("on_create_or_write").build())
                .field(FieldDef.of("trigger_field_ids", FieldType.TEXT).build())
                .field(FieldDef.of("action_id", FieldType.MANY2ONE)
                        .comodel(IrDefs.IR_ACTIONS_SERVER).required(true).ondelete("cascade").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .build());
    }
}
