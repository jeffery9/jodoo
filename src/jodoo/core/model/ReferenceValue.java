package jodoo.core.model;

import java.util.List;

/**
 * Typed Odoo reference value: a {@code (model, id)} pair stored and transmitted
 * on the wire in the existing {@code "model,id"} or {@code [model, id]} format.
 */
public record ReferenceValue(String model, int id) {
    private static final java.util.regex.Pattern MODEL_NAME =
            java.util.regex.Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    public ReferenceValue {
        if (model == null || !MODEL_NAME.matcher(model).matches())
            throw new IllegalArgumentException("invalid reference model: " + model);
        if (id <= 0) throw new IllegalArgumentException("invalid reference id: " + id);
    }

    public static ReferenceValue of(String model, int id) {
        return new ReferenceValue(model, id);
    }

    /** Parses the Odoo {@code "model,id"} or JSON-RPC {@code [model, id]} notation. */
    public static ReferenceValue parse(Object raw) {
        if (raw == null) throw new IllegalArgumentException("reference is required");
        String model;
        String idText;
        if (raw instanceof List<?> list) {
            if (list.size() != 2)
                throw new IllegalArgumentException("invalid reference: " + raw);
            if (list.get(0) == null || list.get(1) == null)
                throw new IllegalArgumentException("invalid reference: " + raw);
            model = String.valueOf(list.get(0)).trim();
            idText = String.valueOf(list.get(1)).trim();
        } else {
            String text = String.valueOf(raw).trim();
            int comma = text.indexOf(',');
            if (comma < 0) throw new IllegalArgumentException("invalid reference: " + text);
            model = text.substring(0, comma).trim();
            idText = text.substring(comma + 1).trim();
        }
        if (!MODEL_NAME.matcher(model).matches())
            throw new IllegalArgumentException("invalid reference model: " + model);
        int id;
        try {
            id = Integer.parseInt(idText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid reference id: " + idText);
        }
        return new ReferenceValue(model, id);
    }

    /** Canonical stored/wire notation {@code "model,id"}. */
    public String format() {
        return model + "," + id;
    }

    @Override
    public String toString() {
        return format();
    }
}
