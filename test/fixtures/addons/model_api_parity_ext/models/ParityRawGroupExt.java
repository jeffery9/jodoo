package jodoo.addons.model_api_parity_ext.models;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jodoo.core.orm.Record;

public class ParityRawGroupExt extends Record<ParityRawGroupExt> {
    public static final String _inherit = "parity.raw_group";
    public static int readGroupCalls;

    public List<Map<String, Object>> readGroup(List<String> groupby, List<String> aggregates,
                                               List<Object> domain, Map<String, Object> kw)
            throws Exception {
        readGroupCalls++;
        Object result = invokeSuper(groupby, aggregates, domain, kw);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("read_group base must return a list");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> rm))
                throw new IllegalStateException("read_group row must be a map");
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : rm.entrySet())
                copy.put(String.valueOf(e.getKey()), e.getValue());
            copy.put("__read_group_layer", true);
            out.add(copy);
        }
        return out;
    }
}
