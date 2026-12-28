package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public class ParityFacade extends Record<ParityFacade> {
    public static final String _name = "parity.facade";
    public static final String _description = "Parity typed facade model";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> tag = fields.Char();
    public static final Field<String> secret = fields.Char().groups("base.group_system");
    public static final Field<Integer> qty = fields.Integer().defaultValue(2);
    public static final Field<String> label =
            fields.Char().computeMethod("_compute_label", "name", "tag");

    public static int copyCalls;
    public static int defaultGetCalls;
    public static int nameCreateCalls;
    public static int fieldsGetCalls;
    public static int readCalls;

    public String _compute_label() {
        return get(name) + "/" + get(tag);
    }

    public List<Integer> copyRecord(Map<String, Object> defaults) throws Exception {
        copyCalls++;
        Map<String, Object> d = new LinkedHashMap<>();
        if (defaults != null) d.putAll(defaults);
        if (!d.containsKey("qty")) d.put("qty", 9);
        Object result = invokeSuper(d);
        if (!(result instanceof List<?> raw))
            throw new IllegalStateException("copy base must return a list");
        List<Integer> ids = new ArrayList<>();
        for (Object o : raw) ids.add(((Number) o).intValue());
        return ids;
    }

    public Map<String, Object> defaultGet(List<String> fields) throws Exception {
        defaultGetCalls++;
        Object result = invokeSuper(fields);
        Map<String, Object> out = new LinkedHashMap<>();
        if (result instanceof Map<?, ?> m)
            for (Map.Entry<?, ?> e : m.entrySet())
                out.put(String.valueOf(e.getKey()), e.getValue());
        out.put("tag", "layer-default");
        return out;
    }

    public List<Object> name_create(String name) throws Exception {
        nameCreateCalls++;
        Object result = invokeSuper(name == null ? null : name.trim());
        if (!(result instanceof List<?> raw))
            throw new IllegalStateException("name_create base must return a list");
        return new ArrayList<>(raw);
    }

    public Map<String, Object> fields_get(List<String> requested) throws Exception {
        fieldsGetCalls++;
        Object result = invokeSuper(requested);
        if (!(result instanceof Map<?, ?> m))
            throw new IllegalStateException("fields_get base must return a map");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            String key = String.valueOf(e.getKey());
            Object value = e.getValue();
            if (value instanceof Map<?, ?> fm) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> fe : fm.entrySet())
                    copy.put(String.valueOf(fe.getKey()), fe.getValue());
                if ("name".equals(key)) copy.put("string", "Layer Name");
                out.put(key, copy);
            } else {
                out.put(key, value);
            }
        }
        return out;
    }

    public List<Map<String, Object>> read(List<Integer> ids, List<String> fields)
            throws Exception {
        readCalls++;
        Object result = invokeSuper(ids, fields);
        if (!(result instanceof List<?> raw))
            throw new IllegalStateException("read base must return a list");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object row : raw) {
            if (!(row instanceof Map<?, ?> rm))
                throw new IllegalStateException("read base must return row maps");
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : rm.entrySet())
                copy.put(String.valueOf(e.getKey()), e.getValue());
            out.add(copy);
        }
        return out;
    }
}
