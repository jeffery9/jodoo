package jodoo.core.model;

import jodoo.core.meta.FieldType;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Static descriptor factories mirroring Odoo's {@code fields} namespace.
 * The lower-case class name is intentional so declarations read
 * {@code fields.Char().required()}.
 */
public final class fields {
    private static final Pattern FIELD_NAME = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern MODEL_NAME = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    private fields() {}

    public static Field<String> Char() { return Field.of(FieldType.CHAR); }
    public static Field<String> Text() { return Field.of(FieldType.TEXT); }
    public static Field<String> Html() { return Field.of(FieldType.HTML); }
    public static Field<Integer> Integer() { return Field.of(FieldType.INTEGER); }
    public static Field<Double> Float() { return Field.of(FieldType.FLOAT); }
    public static Field<Double> Monetary() { return Field.of(FieldType.MONETARY); }
    public static Field<Boolean> Boolean() { return Field.of(FieldType.BOOLEAN); }
    public static Field<String> Date() { return Field.of(FieldType.DATE); }
    public static Field<String> DateTime() { return Field.of(FieldType.DATETIME); }

    public static Field<String> Selection(String... keys) {
        List<String> values = keys == null ? List.of() : List.of(keys);
        for (String key : values)
            if (key == null || key.isBlank())
                throw new IllegalArgumentException("empty selection key");
        Field<String> f = Field.of(FieldType.SELECTION);
        if (!values.isEmpty()) f = f.selectionKeys(values.toArray(String[]::new));
        return f;
    }

    public static Field<Integer> Many2one(Class<?> comodel) {
        return Field.<Integer>of(FieldType.MANY2ONE)
                .withComodel(comodelName(comodel, "Many2one"))
                .withComodelClass(comodel);
    }

    /** Relational descriptor addressing a comodel by model name (no Java comodel class required). */
    public static Field<Integer> Many2one(String comodel) {
        return Field.<Integer>of(FieldType.MANY2ONE).withComodel(requireComodelName(comodel, "Many2one"));
    }

    public static Field<List<Integer>> One2many(Class<?> comodel, String inverse) {
        if (inverse == null || !FIELD_NAME.matcher(inverse).matches())
            throw new IllegalArgumentException("invalid inverse field name: " + inverse);
        return Field.<List<Integer>>of(FieldType.ONE2MANY)
                .withComodel(comodelName(comodel, "One2many"))
                .withInverse(inverse)
                .withComodelClass(comodel);
    }

    /** Relational descriptor addressing a comodel by model name (no Java comodel class required). */
    public static Field<List<Integer>> One2many(String comodel, String inverse) {
        if (inverse == null || !FIELD_NAME.matcher(inverse).matches())
            throw new IllegalArgumentException("invalid inverse field name: " + inverse);
        return Field.<List<Integer>>of(FieldType.ONE2MANY)
                .withComodel(requireComodelName(comodel, "One2many"))
                .withInverse(inverse);
    }

    public static Field<List<Integer>> Many2many(Class<?> comodel) {
        return Field.<List<Integer>>of(FieldType.MANY2MANY)
                .withComodel(comodelName(comodel, "Many2many"))
                .withComodelClass(comodel);
    }

    /** Relational descriptor addressing a comodel by model name (no Java comodel class required). */
    public static Field<List<Integer>> Many2many(String comodel) {
        return Field.<List<Integer>>of(FieldType.MANY2MANY)
                .withComodel(requireComodelName(comodel, "Many2many"));
    }

    public static Field<String> Binary() { return Field.of(FieldType.BINARY); }
    public static Field<String> Image() { return Field.of(FieldType.IMAGE); }
    public static Field<Object> Json() { return Field.of(FieldType.JSON); }
    public static Field<String> Geometry() { return Field.of(FieldType.GEOMETRY); }
    public static Field<String> Reference() { return Field.of(FieldType.REFERENCE); }

    /**
     * Standard Odoo priority selection: keys {@code 0} Normal, {@code 1} Low,
     * {@code 2} High and {@code 3} Very High.
     */
    public static Field<String> Priority() {
        return Field.<String>of(FieldType.SELECTION)
                .selectionKeys("0", "1", "2", "3")
                .selectionLabel("0", "Normal")
                .selectionLabel("1", "Low")
                .selectionLabel("2", "High")
                .selectionLabel("3", "Very High");
    }

    /**
     * Flexible properties field projected onto the existing JSON field type and
     * flexible-property service contract (no new field type is introduced).
     */
    public static Field<Object> Properties() {
        return Field.<Object>of(FieldType.JSON).label("Properties");
    }

    private static String comodelName(Class<?> comodel, String factory) {
        if (comodel == null)
            throw new IllegalArgumentException(factory + " comodel is required");
        String name = ModelAttributes.modelName(comodel);
        return requireComodelName(name, factory);
    }

    private static String requireComodelName(String name, String factory) {
        if (name == null || !MODEL_NAME.matcher(name).matches())
            throw new IllegalArgumentException(factory + " comodel is not a valid model name: " + name);
        return name;
    }
}
