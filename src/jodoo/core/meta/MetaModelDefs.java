package jodoo.core.meta;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Declarative meta-model definitions (Odoo ir.model / ir.model.fields /
 * ir.model.constraint). These are core ORM machinery, not business models:
 * they describe ModelDef instances as ordinary queryable records.
 */
public final class MetaModelDefs {
    public static final String IR_MODEL = "ir.model";
    public static final String IR_MODEL_FIELD = "ir.model.fields";
    public static final String IR_MODEL_CONSTRAINT = "ir.model.constraint";
    public static final String IR_MODEL_DATA = "ir.model.data";

    private MetaModelDefs() {}

    public static List<String> names() {
        return List.of(IR_MODEL, IR_MODEL_FIELD, IR_MODEL_CONSTRAINT, IR_MODEL_DATA);
    }

    /** Models whose records describe ModelDef declarations (as opposed to ordinary data). */
    public static List<String> declarationNames() {
        return List.of(IR_MODEL, IR_MODEL_FIELD, IR_MODEL_CONSTRAINT);
    }

    public static boolean isMetaModel(String name) {
        return name != null && names().contains(name);
    }

    public static boolean isDeclarationModel(String name) {
        return name != null && declarationNames().contains(name);
    }

    public static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>();
        out.add(ModelDef.define("base", IR_MODEL)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("base", "manual", "module").defaultValue("manual").build())
                .field(FieldDef.of("info", FieldType.TEXT).build())
                .field(FieldDef.of("abstract", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("transient", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("rec_name", FieldType.CHAR).build())
                .field(FieldDef.of("inherit", FieldType.TEXT).build())
                .field(FieldDef.of("inherits", FieldType.TEXT).build())
                .field(FieldDef.of("modules", FieldType.TEXT).build())
                .field(FieldDef.of("field_ids", FieldType.ONE2MANY)
                        .comodel(IR_MODEL_FIELD).inverse("model_id").build())
                .field(FieldDef.of("constraint_ids", FieldType.ONE2MANY)
                        .comodel(IR_MODEL_CONSTRAINT).inverse("model_id").build())
                .build());
        out.add(ModelDef.define("base", IR_MODEL_FIELD)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("model_id", FieldType.MANY2ONE)
                        .comodel(IR_MODEL).required(true).ondelete("cascade").build())
                .field(FieldDef.of("field_description", FieldType.CHAR).build())
                .field(FieldDef.of("ttype", FieldType.SELECTION)
                        .selection(types()).required(true).build())
                .field(FieldDef.of("required", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("readonly", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("store", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("ondelete", FieldType.SELECTION)
                        .selection("restrict", "set_null", "set_default", "cascade").build())
                .field(FieldDef.of("comodel_id", FieldType.MANY2ONE)
                        .comodel(IR_MODEL).ondelete("set_null").build())
                .field(FieldDef.of("inverse", FieldType.CHAR).build())
                .field(FieldDef.of("compute", FieldType.TEXT).build())
                .field(FieldDef.of("depends", FieldType.TEXT).build())
                .field(FieldDef.of("selection", FieldType.TEXT).build())
                .field(FieldDef.of("default_value", FieldType.CHAR).build())
                .field(FieldDef.of("digits", FieldType.INTEGER).build())
                .field(FieldDef.of("precision", FieldType.CHAR).build())
                .field(FieldDef.of("currency_field", FieldType.CHAR).build())
                .field(FieldDef.of("groups", FieldType.TEXT).build())
                .field(FieldDef.of("mask_policy", FieldType.CHAR).build())
                .field(FieldDef.of("reveal_groups", FieldType.TEXT).build())
                .field(FieldDef.of("protect_mode", FieldType.CHAR).build())
                .field(FieldDef.of("key_id", FieldType.CHAR).build())
                .field(FieldDef.of("srid", FieldType.INTEGER).build())
                .field(FieldDef.of("geometry_type", FieldType.CHAR).build())
                .field(FieldDef.of("track", FieldType.BOOLEAN).defaultValue(false).build())
                .build());
        out.add(ModelDef.define("base", IR_MODEL_CONSTRAINT)
                .field(FieldDef.of("model_id", FieldType.MANY2ONE)
                        .comodel(IR_MODEL).required(true).ondelete("cascade").build())
                .field(FieldDef.of("fields", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("method", FieldType.CHAR).required(true).build())
                .build());
        out.add(ModelDef.define("base", IR_MODEL_DATA)
                .recName("complete_name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("module", FieldType.CHAR).required(true)
                        .defaultValue("__main__").build())
                .field(FieldDef.of("model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("noupdate", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("complete_name", FieldType.CHAR)
                        .compute("module + '.' + name", "module", "name").build())
                .field(FieldDef.of("reference", FieldType.CHAR)
                        .compute("model + ',' + res_id", "model", "res_id").build())
                .field(FieldDef.of("date_init", FieldType.DATE).build())
                .field(FieldDef.of("date_update", FieldType.DATE).build())
                .build());
        return out;
    }

    private static String[] types() {
        return Arrays.stream(FieldType.values())
                .map(t -> t.name().toLowerCase(java.util.Locale.ROOT))
                .collect(Collectors.toList()).toArray(String[]::new);
    }
}
