package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Model exposing a two-parameter fields_get override receiving requested fields and attributes. */
public class ParitySchema extends Record<ParitySchema> {
    public static final String _name = "parity.schema";
    public static final String _description = "Parity schema metadata model";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> code = fields.Char();
    public static final Field<Integer> rank = fields.Integer();
    public static int fieldsGetCalls;
    public static List<String> lastRequested;
    public static List<String> lastAttributes;

    public Map<String, Object> fields_get(List<String> requested, List<String> attributes)
            throws Exception {
        fieldsGetCalls++;
        lastRequested = requested == null ? null : new ArrayList<>(requested);
        lastAttributes = attributes == null ? null : new ArrayList<>(attributes);
        Object result = invokeSuper(requested, attributes);
        if (!(result instanceof Map<?, ?> m))
            throw new IllegalStateException("fields_get base must return a map");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet())
            out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }
}
