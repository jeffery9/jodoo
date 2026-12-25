package jodoo.core.meta;

/** Minimal Odoo field types supported by the core. */
public enum FieldType {
    CHAR, TEXT, HTML, INTEGER, FLOAT, MONETARY, BOOLEAN, DATE, DATETIME, SELECTION,
    BINARY, IMAGE, JSON, GEOMETRY,
    MANY2ONE, ONE2MANY, MANY2MANY, REFERENCE;

    public static FieldType parse(String s) {
        if (s == null) throw new IllegalArgumentException("null field type");
        return valueOf(s.trim().toUpperCase(java.util.Locale.ROOT));
    }

    public boolean isRelational() {
        return this == MANY2ONE || this == ONE2MANY || this == MANY2MANY;
    }
}
