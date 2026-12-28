package jodoo.addons.model_api_parity_ext.models;

import java.util.Map;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public class ParityFacadeExt extends Record<ParityFacadeExt> {
    public static final String _inherit = "parity.facade";
    public static int copyCalls;

    public List<Integer> copyRecord(Map<String, Object> defaults) throws Exception {
        copyCalls++;
        Map<String, Object> d = new LinkedHashMap<>();
        if (defaults != null) d.putAll(defaults);
        if (!d.containsKey("tag")) d.put("tag", "ext");
        Object result = invokeSuper(d);
        if (!(result instanceof List<?> raw))
            throw new IllegalStateException("copy base must return a list");
        List<Integer> ids = new ArrayList<>();
        for (Object o : raw) ids.add(((Number) o).intValue());
        return ids;
    }
}
