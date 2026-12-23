package jodoo.core;

import java.util.List;
import java.util.Map;

/** Generic JSONB-style record storage: no DDL when models change. */
public interface Store {
    Map<String, Object> get(String model, int id);
    void put(String model, int id, Map<String, Object> data);
    int nextId(String model);
    List<Integer> ids(String model);
    void delete(String model, int id);
}
