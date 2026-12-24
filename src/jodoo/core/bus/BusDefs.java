package jodoo.core.bus;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/** Odoo-style {@code bus.bus} notification record store. */
public final class BusDefs {
    public static final String BUS = "bus.bus";

    private BusDefs() {}

    public static List<ModelDef> defs() {
        return List.of(ModelDef.define("base", BUS)
                .recName("channel")
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("message", FieldType.TEXT).required(true).build())
                .build());
    }
}
