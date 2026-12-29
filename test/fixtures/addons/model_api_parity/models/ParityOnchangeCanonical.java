package jodoo.addons.model_api_parity.models;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.Onchange;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityOnchangeCanonical extends Record<ParityOnchangeCanonical> {
    public static final String _name = "parity.onchange_canonical";
    public static final Field<String> name = fields.Char();
    public static final Field<String> note = fields.Char();
    public static final Field<String> computed = fields.Char();

    public static int calls;
    public static List<Integer> lastIds = List.of();
    public static List<String> lastFieldNames = List.of();
    public static Map<String, Object> lastSpec = Map.of();

    @Onchange({"name"})
    public void _onchange_name() throws Exception {
        set(computed, "A:" + get(name));
    }

    public Map<String, Object> onchange(List<Integer> ids, Map<String, Object> changes,
                                        List<String> fieldNames, Map<String, Object> fieldsSpec)
            throws Exception {
        calls++;
        lastIds = ids == null ? List.of() : List.copyOf(ids);
        lastFieldNames = fieldNames == null ? List.of() : List.copyOf(fieldNames);
        lastSpec = fieldsSpec == null ? Map.of() : new LinkedHashMap<>(fieldsSpec);
        Object base = invokeSuper(ids, changes, fieldNames, fieldsSpec);
        Map<String, Object> value = new LinkedHashMap<>();
        if (base instanceof Map<?, ?> bm && bm.get("value") instanceof Map<?, ?> bv)
            for (Map.Entry<?, ?> e : bv.entrySet())
                value.put(String.valueOf(e.getKey()), e.getValue());
        value.put("note", "canonical:" + String.join(",", lastFieldNames));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("value", value);
        return out;
    }
}
