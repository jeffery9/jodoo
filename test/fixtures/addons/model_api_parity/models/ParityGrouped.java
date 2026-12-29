package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ParityGrouped extends Record<ParityGrouped> {
    public static final String _name = "parity.grouped";
    public static final String _description = "Parity formatted read group model";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> group_name = fields.Char();
    public static final Field<Integer> amount = fields.Integer();
    public static final Field<String> date_value = fields.Date();

    public static int formattedCalls;
    public static int groupingSetCalls;

    public List<Map<String, Object>> formattedReadGroup(List<String> groupby,
                                                        List<String> aggregates,
                                                        List<Object> domain,
                                                        Map<String, Object> kw) throws Exception {
        formattedCalls++;
        Object result = invokeSuper(groupby, aggregates, domain, kw);
        if (!(result instanceof List<?> raw))
            throw new IllegalStateException("formatted_read_group base must return a list");
        return markRows(raw, "__formatted_layer");
    }

    public List<List<Map<String, Object>>> formatted_read_grouping_sets(
            List<List<String>> groupingSets, List<String> aggregates,
            List<Object> domain, Map<String, Object> kw) throws Exception {
        groupingSetCalls++;
        Object result = invokeSuper(groupingSets, aggregates, domain, kw);
        if (!(result instanceof List<?> raw))
            throw new IllegalStateException("formatted_read_grouping_sets base must return a list");
        List<List<Map<String, Object>>> out = new ArrayList<>();
        for (Object set : raw) {
            if (!(set instanceof List<?> rows))
                throw new IllegalStateException("grouping set result must be a list");
            out.add(markRows(rows, "__sets_layer"));
        }
        return out;
    }

    private static List<Map<String, Object>> markRows(List<?> rows, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> rm))
                throw new IllegalStateException("read_group row must be a map");
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : rm.entrySet()) copy.put(String.valueOf(e.getKey()), e.getValue());
            copy.put(key, true);
            out.add(copy);
        }
        return out;
    }
}
