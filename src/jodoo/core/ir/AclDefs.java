package jodoo.core.ir;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.res.ResDefs;

import java.util.ArrayList;
import java.util.List;

/** Odoo base access-control declarations: ir.model.access (model ACL) and ir.rule (record rules). */
public final class AclDefs {
    public static final String IR_MODEL_ACCESS = "ir.model.access";
    public static final String IR_RULE = "ir.rule";

    private AclDefs() {}

    public static List<String> names() { return List.of(IR_MODEL_ACCESS, IR_RULE); }

    public static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>();
        out.add(ModelDef.define("base", IR_MODEL_ACCESS)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("model_id", FieldType.MANY2ONE)
                        .comodel(MetaModelDefs.IR_MODEL).required(true).ondelete("cascade").build())
                .field(FieldDef.of("group_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_GROUPS).ondelete("restrict").build())
                .field(FieldDef.of("perm_read", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("perm_write", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("perm_create", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("perm_unlink", FieldType.BOOLEAN).defaultValue(false).build())
                .build());
        out.add(ModelDef.define("base", IR_RULE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("model_id", FieldType.MANY2ONE)
                        .comodel(MetaModelDefs.IR_MODEL).required(true).ondelete("cascade").build())
                .field(FieldDef.of("groups", FieldType.MANY2MANY)
                        .comodel(ResDefs.RES_GROUPS).build())
                .field(FieldDef.of("domain_force", FieldType.TEXT).build())
                .field(FieldDef.of("perm_read", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("perm_write", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("perm_create", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("perm_unlink", FieldType.BOOLEAN).defaultValue(true).build())
                .build());
        return out;
    }
}
