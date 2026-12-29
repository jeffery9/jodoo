package jodoo.addons.model_api_parity_ext.models;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jodoo.core.orm.Record;

public class ParityOnchangeLayerExt extends Record<ParityOnchangeLayerExt> {
    public static final String _inherit = "parity.onchange_layer";
    public static int canonicalCalls;

    public Map<String, Object> onchange(List<Integer> ids, Map<String, Object> changes,
                                        List<String> fieldNames, Map<String, Object> fieldsSpec)
            throws Exception {
        canonicalCalls++;
        Object base = invokeSuper(ids, changes, fieldNames, fieldsSpec);
        if (!(base instanceof Map<?, ?> bm))
            throw new IllegalStateException("onchange base must return a map");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : bm.entrySet())
            out.put(String.valueOf(e.getKey()), e.getValue());
        Map<String, Object> value = new LinkedHashMap<>();
        if (bm.get("value") instanceof Map<?, ?> bv)
            for (Map.Entry<?, ?> e : bv.entrySet())
                value.put(String.valueOf(e.getKey()), e.getValue());
        value.put("layer_ext", "4:" + (ids == null ? 0 : ids.size())
                + ":" + String.join(",", fieldNames == null ? List.of() : fieldNames));
        out.put("value", value);
        return out;
    }
}
