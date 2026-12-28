package jodoo.core.meta;

import java.util.Locale;

/** Referential action when a referenced record is unlinked (Odoo ondelete). */
public enum OnDelete {
    RESTRICT, SET_NULL, CASCADE, SET_DEFAULT;

    public static OnDelete parse(String s) {
        if (s == null) return null;
        return valueOf(s.trim().toUpperCase(Locale.ROOT).replace(' ', '_'));
    }

    /** Odoo defaults: m2o/m2m set null, o2m cascade. */
    public static OnDelete defaultFor(String typeName) {
        return switch (typeName) {
            case "ONE2MANY" -> CASCADE;
            case "MANY2ONE", "MANY2MANY" -> SET_NULL;
            default -> null;
        };
    }
}
