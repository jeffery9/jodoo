package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;

public class ParityPerItem extends Record<ParityPerItem> {
    public static final String _name = "parity.per_item";
    public static final String _description = "Parity per-item create override model";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> marker = fields.Char();

    public static int createCalls;

    public Integer create(Map<String, Object> vals) throws Exception {
        createCalls++;
        Map<String, Object> m = new LinkedHashMap<>();
        if (vals != null) m.putAll(vals);
        m.putIfAbsent("marker", "per-item");
        Object result = invokeSuper(m);
        return ((Number) result).intValue();
    }
}
