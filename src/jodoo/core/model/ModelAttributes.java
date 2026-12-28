package jodoo.core.model;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * Reads the Odoo-style static model declarations shared by the runtime, the
 * field factories and the model-class compiler.
 */
public final class ModelAttributes {
    private ModelAttributes() {}

    /**
     * Returns the model name declared by static {@code _name} on {@code type},
     * or {@code null} when the class declares no usable model name (for example
     * a pure {@code _inherit} extension).
     */
    public static String modelName(Class<?> type) {
        if (type == null) return null;
        Field field;
        try {
            field = type.getDeclaredField("_name");
        } catch (NoSuchFieldException e) {
            return null;
        }
        if (!Modifier.isStatic(field.getModifiers())) return null;
        try {
            field.setAccessible(true);
            Object value = field.get(null);
            return value instanceof String name && !name.isEmpty() ? name : null;
        } catch (IllegalAccessException | RuntimeException e) {
            throw new IllegalArgumentException("cannot read model attribute _name on "
                    + type.getName(), e);
        }
    }
}
