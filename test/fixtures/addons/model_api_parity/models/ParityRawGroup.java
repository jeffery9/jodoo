package jodoo.addons.model_api_parity.models;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityRawGroup extends Record<ParityRawGroup> {
    public static final String _name = "parity.raw_group";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> group_name = fields.Char();
    public static final Field<Integer> amount = fields.Integer();

    public static int rawCalls;

    public List<Map<String, Object>> _read_group(List<String> groupby,
                                                 List<String> aggregates,
                                                 List<Object> domain,
                                                 Map<String, Object> kw) throws Exception {
        rawCalls++;
        Object result = invokeSuper(groupby, aggregates, domain, kw);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("_read_group base must return a list");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> rm))
                throw new IllegalStateException("read_group row must be a map");
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : rm.entrySet())
                copy.put(String.valueOf(e.getKey()), e.getValue());
            copy.put("__raw_layer", true);
            out.add(copy);
        }
        return out;
    }
}
