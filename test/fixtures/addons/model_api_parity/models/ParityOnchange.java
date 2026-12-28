package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;

public class ParityOnchange extends Record<ParityOnchange> {
    public static final String _name = "parity.onchange";
    public static final Field<String> name = fields.Char();
    public static final Field<String> note = fields.Char();

    public static int onchangeCalls;

    public Map<String, Object> onchange(Map<String, Object> values, String fieldName,
                                        Map<String, Object> fieldOnchange) throws Exception {
        onchangeCalls++;
        Object base = invokeSuper(values, fieldName, fieldOnchange);
        Map<String, Object> value = new LinkedHashMap<>();
        if (base instanceof Map<?, ?> bm && bm.get("value") instanceof Map<?, ?> bv)
            for (Map.Entry<?, ?> e : bv.entrySet())
                value.put(String.valueOf(e.getKey()), e.getValue());
        value.put("note", "onchange:" + fieldName);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("value", value);
        return out;
    }
}
