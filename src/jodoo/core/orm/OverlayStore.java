package jodoo.core.orm;

import jodoo.core.store.Store;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Writable in-memory overlay for one model record; other models or rows stay
 * read-only. Shared by onchange staged evaluation and typed pseudo-records
 * created with {@code ModelSet.newRecord}.
 */
final class OverlayStore implements Store {
    /** Synthetic id for an unsaved pseudo-record (Odoo NewId analogue). */
    static final int NEW_ID = -1;

    private final Store base;
    private final String model;
    private final int id;
    private final Map<String, Object> staged = new LinkedHashMap<>();
    private final Set<String> touched = new LinkedHashSet<>();

    OverlayStore(Store base, String model, int id, Map<String, Object> input) {
        if (base == null) throw new IllegalArgumentException("base store is required");
        if (model == null || model.isBlank())
            throw new IllegalArgumentException("overlay model is required");
        this.base = base;
        this.model = model;
        this.id = id;
        if (input != null)
            for (Map.Entry<String, Object> e : input.entrySet())
                if (!"id".equals(e.getKey())) staged.put(e.getKey(), e.getValue());
    }

    @Override
    public Map<String, Object> get(String m, int rid) {
        if (!model.equals(m) || rid != id) return base.get(m, rid);
        Map<String, Object> row = base.get(m, rid);
        Map<String, Object> merged = new LinkedHashMap<>(row == null ? Map.of() : row);
        merged.putAll(staged);
        merged.remove("id");
        return merged;
    }

    @Override
    public void put(String m, int rid, Map<String, Object> data) {
        if (!model.equals(m) || rid != id)
            throw new UnsupportedOperationException("overlay is read-only for other records");
        Map<String, Object> next = new LinkedHashMap<>(data == null ? Map.of() : data);
        next.remove("id");
        Map<String, Object> prev = get(model, id);
        for (Map.Entry<String, Object> e : next.entrySet())
            if (!Objects.equals(prev.get(e.getKey()), e.getValue()))
                touched.add(e.getKey());
        for (Iterator<String> it = touched.iterator(); it.hasNext();)
            if (!next.containsKey(it.next())) it.remove();
        staged.clear();
        staged.putAll(next);
    }

    @Override public int nextId(String m) {
        throw new UnsupportedOperationException("overlay cannot allocate ids");
    }

    @Override public List<Integer> ids(String m) { return base.ids(m); }

    @Override public void delete(String m, int rid) {
        throw new UnsupportedOperationException("overlay cannot delete records");
    }

    void stageSilent(String field, Object value) { staged.put(field, value); }

    Set<String> touchedFields() { return touched; }

    Map<String, Object> touchedValues() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String field : touched) out.put(field, staged.get(field));
        return out;
    }
}
