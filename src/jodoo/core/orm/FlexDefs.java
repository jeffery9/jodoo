package jodoo.core.orm;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/** R32 Flex Field persistence models: structures, combinations, definitions and JSON buckets. */
public final class FlexDefs {
    public static final String STRUCTURE = "flex.structure";
    public static final String REVISION = "flex.structure.revision";
    public static final String COMBINATION = "flex.combination";
    public static final String DEFINITION = "flex.definition";
    public static final String BUCKET = "flex.property.bucket";
    public static final String COMPANY_VALUE = "flex.company.value";

    private FlexDefs() {}

    public static List<ModelDef> defs() {
        return List.of(structure(), revision(), combination(), definition(), bucket(), companyValue());
    }

    private static ModelDef structure() {
        return ModelDef.define("base", STRUCTURE)
                .recName("code")
                .field(FieldDef.of("code", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .build();
    }

    private static ModelDef revision() {
        return ModelDef.define("base", REVISION)
                .field(FieldDef.of("structure_id", FieldType.MANY2ONE)
                        .comodel(STRUCTURE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("version", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("frozen", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("segments", FieldType.TEXT).required(true).build())
                .build();
    }

    private static ModelDef combination() {
        return ModelDef.define("base", COMBINATION)
                .immutable(true)
                .field(FieldDef.of("revision_id", FieldType.MANY2ONE)
                        .comodel(REVISION).required(true).ondelete("cascade").build())
                .field(FieldDef.of("canonical_key", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("segment_values", FieldType.TEXT).required(true).build())
                .build();
    }

    private static ModelDef definition() {
        return ModelDef.define("base", DEFINITION)
                .field(FieldDef.of("model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("revision", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("attributes", FieldType.TEXT).required(true).build())
                .build();
    }

    private static ModelDef bucket() {
        return ModelDef.define("base", BUCKET)
                .field(FieldDef.of("container_model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("container_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("child_model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("child_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("revision", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("context_key", FieldType.CHAR).defaultValue("default").build())
                .field(FieldDef.of("values", FieldType.TEXT).defaultValue("{}").build())
                .field(FieldDef.of("tombstones", FieldType.TEXT).defaultValue("{}").build())
                .build();
    }

    private static ModelDef companyValue() {
        return ModelDef.define("base", COMPANY_VALUE)
                .field(FieldDef.of("model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("field", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("values", FieldType.TEXT).defaultValue("{}").build())
                .build();
    }
}
