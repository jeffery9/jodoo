package jodoo.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MemoryStore implements Store {
    private final Map<String, Map<Integer, Map<String, Object>>> data = new HashMap<>();
    private final Map<String, Integer> seq = new HashMap<>();

    @Override
    public synchronized Map<String, Object> get(String model, int id) {
        Map<Integer, Map<String, Object>> table = data.get(model);
        if (table == null) return null;
        Map<String, Object> rec = table.get(id);
        return rec == null ? null : new LinkedHashMap<>(rec);
    }

    @Override
    public synchronized void put(String model, int id, Map<String, Object> row) {
        data.computeIfAbsent(model, k -> new LinkedHashMap<>())
                .put(id, new LinkedHashMap<>(row));
        seq.merge(model, id, Math::max);
    }

    @Override
    public synchronized int nextId(String model) {
        return seq.merge(model, 1, Integer::sum);
    }

    @Override
    public synchronized List<Integer> ids(String model) {
        Map<Integer, Map<String, Object>> table = data.get(model);
        return table == null ? List.of() : new ArrayList<>(table.keySet());
    }

    @Override
    public synchronized void delete(String model, int id) {
        Map<Integer, Map<String, Object>> table = data.get(model);
        if (table != null) table.remove(id);
    }
}
