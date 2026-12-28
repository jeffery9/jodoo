package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public class ParityBatch extends Record<ParityBatch> {
    public static final String _name = "parity.batch";
    public static final String _description = "Parity batch create model";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> marker = fields.Char();
    public static final Field<Integer> seq = fields.Integer();

    public static int createMultiCalls;

    public List<Integer> createMulti(List<Map<String, Object>> vals) throws Exception {
        createMultiCalls++;
        List<Map<String, Object>> marked = new ArrayList<>();
        for (Object raw : vals) {
            if (!(raw instanceof Map<?, ?> rm))
                throw new IllegalArgumentException("create_multi expects value maps");
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : rm.entrySet())
                m.put(String.valueOf(e.getKey()), e.getValue());
            m.putIfAbsent("marker", "batch");
            marked.add(m);
        }
        Object result = invokeSuper(marked);
        if (!(result instanceof List<?> raw))
            throw new IllegalStateException("create_multi base must return a list");
        List<Integer> ids = new ArrayList<>();
        for (Object o : raw) ids.add(((Number) o).intValue());
        return ids;
    }
}
