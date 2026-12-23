package jodoo.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Generic JSONB-style record storage: no DDL when models change. */
public interface Store {
    Map<String, Object> get(String model, int id);

    /** Batch read; stores with a multi-row query override this to avoid per-row round trips. */
    default Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        for (int id : ids) out.put(id, get(model, id));
        return out;
    }
    void put(String model, int id, Map<String, Object> data);
    int nextId(String model);
    List<Integer> ids(String model);
    void delete(String model, int id);
}
