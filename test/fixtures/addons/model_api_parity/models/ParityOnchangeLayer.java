package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.Onchange;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;

public class ParityOnchangeLayer extends Record<ParityOnchangeLayer> {
    public static final String _name = "parity.onchange_layer";
    public static final Field<String> name = fields.Char();
    public static final Field<String> computed = fields.Char();
    public static final Field<String> layered = fields.Char();
    public static final Field<String> layer_ext = fields.Char();

    public static int layerCalls;

    @Onchange({"name"})
    public void _onchange_name() throws Exception {
        layerCalls++;
        set(computed, "base:" + get(name));
    }

    public Map<String, Object> onchange(Map<String, Object> values, String fieldName,
                                        Map<String, Object> fieldOnchange) throws Exception {
        Object base = invokeSuper(values, fieldName, fieldOnchange);
        Map<String, Object> value = new LinkedHashMap<>();
        if (base instanceof Map<?, ?> bm && bm.get("value") instanceof Map<?, ?> bv)
            for (Map.Entry<?, ?> e : bv.entrySet())
                value.put(String.valueOf(e.getKey()), e.getValue());
        value.put("layered", "layer:" + fieldName);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("value", value);
        out.put("warning", Map.of("title", "Layer"));
        out.put("domain", Map.of("name", List.of(List.of("name", "!=", "blocked"))));
        return out;
    }
}
