package jodoo.addons.model_api_ext.models;

import java.util.Map;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;

public class DemoNoteExt extends Record<DemoNoteExt> {
    public static final String _inherit = "demo.note";
    public int create(Map<String, Object> vals) throws Exception {
        Map<String, Object> next = new LinkedHashMap<>(vals);
        Object name = next.get("name");
        next.put("name", (name == null ? "note" : String.valueOf(name)) + "!");
        Object id = invokeSuper(next);
        if (!(id instanceof Number n))
            throw new IllegalStateException("base create did not return an id");
        return n.intValue();
    }

    public List<Integer> search(List<Object> domain, Map<String, Object> kw) throws Exception {
        @SuppressWarnings("unchecked")
        List<Integer> ids = (List<Integer>) invokeSuper(domain, kw);
        return ids;
    }
}
