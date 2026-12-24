package jodoo.core.ir;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;

import java.util.List;

/** Declarative Odoo ir.sequence and ir.sequence.date_range models. */
public final class SequenceDefs {
    public static final String DATE_RANGE = "ir.sequence.date_range";

    private SequenceDefs() {}

    public static List<ModelDef> defs() {
        return List.of(sequence(), dateRange());
    }

    private static ModelDef sequence() {
        return ModelDef.define("base", SequenceService.MODEL)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("prefix", FieldType.CHAR).build())
                .field(FieldDef.of("suffix", FieldType.CHAR).build())
                .field(FieldDef.of("padding", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("number_increment", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("number_next", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("number_next_actual", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("use_date_range", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("implementation", FieldType.SELECTION)
                        .selection("standard", "no_gap").defaultValue("standard").build())
                .field(FieldDef.of("date_range_ids", FieldType.ONE2MANY)
                        .comodel(DATE_RANGE).inverse("sequence_id").build())
                .method("_check_sequence", (c, a) -> {
                    Env env = Env.of(c.env);
                    for (int id : c.ids) SequenceService.validate(env.store.get(SequenceService.MODEL, id));
                    return true;
                })
                .method("next_by_id", (c, a) -> {
                    int id = c.ids.isEmpty() ? ((Number) a[0]).intValue() : c.ids.get(0);
                    return SequenceService.nextById(Env.of(c.env), id);
                })
                .method("next_by_code", (c, a) ->
                        SequenceService.nextByCode(Env.of(c.env), String.valueOf(a[0])))
                .constraint(List.of("prefix", "suffix", "padding", "number_increment",
                        "number_next_actual"), "_check_sequence")
                .build();
    }

    private static ModelDef dateRange() {
        return ModelDef.define("base", DATE_RANGE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("sequence_id", FieldType.MANY2ONE)
                        .comodel(SequenceService.MODEL).required(true).ondelete("cascade").build())
                .field(FieldDef.of("date_from", FieldType.DATE).required(true).build())
                .field(FieldDef.of("date_to", FieldType.DATE).required(true).build())
                .field(FieldDef.of("number_next_actual", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }
}
