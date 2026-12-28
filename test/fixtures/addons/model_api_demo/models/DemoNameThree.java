package jodoo.addons.model_api_demo.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public class DemoNameThree extends Record<DemoNameThree> {
    public static final String _name = "demo.name_three";
    public static final Field<String> name = fields.Char().required();

    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain, int limit)
            throws Exception {
        Object result = invokeSuper(needle, domain, limit);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("base name_search did not return rows");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) row);
            Object name = copy.get("name");
            copy.put("name", "T:" + name);
            out.add(copy);
        }
        return out;
    }
}
