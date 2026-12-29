package jodoo.addons.model_api_parity_ext.models;

import java.util.LinkedHashMap;
import java.util.Map;
import jodoo.core.orm.Record;

public class ParityOnchangeCanonicalExt extends Record<ParityOnchangeCanonicalExt> {
    public static final String _inherit = "parity.onchange_canonical";
    public static int legacyCalls;

    public Map<String, Object> onchange(Map<String, Object> values, String fieldName,
                                        Map<String, Object> fieldOnchange) throws Exception {
        legacyCalls++;
        Object base = invokeSuper(values, fieldName, fieldOnchange);
        Map<String, Object> value = new LinkedHashMap<>();
        if (base instanceof Map<?, ?> bm && bm.get("value") instanceof Map<?, ?> bv)
            for (Map.Entry<?, ?> e : bv.entrySet())
                value.put(String.valueOf(e.getKey()), e.getValue());
        value.put("note", value.get("note") + ":legacy-ext");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("value", value);
        return out;
    }
}
