package jodoo.core.geo;

import jodoo.core.geo.GeoGeometry.Bbox;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.orm.Env;
import jodoo.core.store.Cursor;
import jodoo.core.store.Store;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * R36 spatial candidate index SPI over the generic {@link Store}.
 * Implementations return a superset of ids for a bounding box; exact geometry
 * predicates always run in Java. A {@code null} result means "widening", so
 * callers must never treat it as an empty candidate set.
 */
public interface SpatialIndex {
    void update(String model, int id, Map<String, Object> row);

    void remove(String model, int id, Map<String, Object> row);

    /** Restores an entry after an Env rollback; row is the pre-write snapshot. */
    default void restore(String model, int id, Map<String, Object> row) {
        if (row == null) remove(model, id, null);
        else update(model, id, row);
    }

    /** Candidates for one GEOMETRY field intersecting {@code bbox}, or null to widen. */
    Set<Integer> candidates(String model, String field, Bbox bbox);

    void clear(String model, String field);

    void rebuild(Env env);

    /** Per-Store index registry; defaults to a bounded grid index. */
    Map<Store, SpatialIndex> REGISTRY = new WeakHashMap<>();

    static SpatialIndex of(Store store) {
        return of(store, null);
    }

    /** Returns the Store's index, giving the default grid index its Registry view. */
    static SpatialIndex of(Store store, Registry reg) {
        if (store == null) throw new IllegalArgumentException("store is required");
        synchronized (REGISTRY) {
            SpatialIndex index = REGISTRY.get(store);
            if (index == null) {
                index = new GridSpatialIndex(reg);
                REGISTRY.put(store, index);
            } else if (reg != null && index instanceof GridSpatialIndex grid) {
                grid.setRegistry(reg);
            }
            return index;
        }
    }

    /** Installs a custom index (for example an optional PostGIS-backed SPI implementation). */
    static void register(Store store, SpatialIndex index) {
        if (store == null || index == null)
            throw new IllegalArgumentException("store and index are required");
        synchronized (REGISTRY) { REGISTRY.put(store, index); }
    }

    static void reset(Store store) { synchronized (REGISTRY) { REGISTRY.remove(store); } }

    /** Extracts a geometry from a stored row, honouring the bbox sidecar when present. */
    static Bbox rowBbox(FieldDef f, Map<String, Object> row) {
        if (f == null || f.type != FieldType.GEOMETRY || row == null) return null;
        String p = f.name + "__";
        if (row.get(p + "minx") instanceof Number minX
                && row.get(p + "miny") instanceof Number minY
                && row.get(p + "maxx") instanceof Number maxX
                && row.get(p + "maxy") instanceof Number maxY) {
            try {
                return new Bbox(minX.doubleValue(), minY.doubleValue(),
                        maxX.doubleValue(), maxY.doubleValue());
            } catch (IllegalArgumentException ignored) { /* fall through to geometry parse */ }
        }
        Object raw = row.get(f.name);
        if (raw == null) return null;
        try { return GeoGeometry.parse(raw, f).bbox(); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    /** Bounded cell grid over geometry bounding boxes, maintained through Env undo/commit. */
    final class GridSpatialIndex implements SpatialIndex {
        private static final int MAX_CELLS = 65_536;
        private static final int MAX_ENTRIES = 100_000;

        private final double cellSize;
        private final Map<CellKey, Set<Integer>> cells = new LinkedHashMap<>();
        private final Map<EntryKey, Bbox> entries = new LinkedHashMap<>();
        private Registry registry;
        private boolean saturated;

        public GridSpatialIndex() { this(1.0, null); }
        public GridSpatialIndex(Registry registry) { this(1.0, registry); }

        public GridSpatialIndex(double cellSize, Registry registry) {
            if (!Double.isFinite(cellSize) || cellSize <= 0 || cellSize > 1_000_000)
                throw new IllegalArgumentException("invalid spatial cell size");
            this.cellSize = cellSize;
            this.registry = registry;
        }

        public synchronized void setRegistry(Registry registry) { this.registry = registry; }
        public synchronized Registry registry() { return registry; }

        @Override public synchronized void update(String model, int id, Map<String, Object> row) {
            if (model == null || row == null) return;
            remove(model, id, null);
            if (saturated) return;
            if (entries.size() >= MAX_ENTRIES) { saturated = true; return; }
            Model def = registry == null ? null : registry.model(model);
            if (def == null && row.get("__model_def") instanceof Model m) def = m;
            Map<String, FieldDef> fields = def == null ? Map.of() : def.fields;
            for (Map.Entry<String, Object> e : row.entrySet()) {
                String key = e.getKey();
                if (key.contains("__") || e.getValue() == null) continue;
                FieldDef f = fields.get(key);
                if (f == null || f.type != FieldType.GEOMETRY) continue;
                Bbox b = rowBbox(f, row);
                if (b == null) continue;
                addCells(model, key, id, b);
            }
        }

        @Override public synchronized void remove(String model, int id, Map<String, Object> row) {
            if (model == null) return;
            List<EntryKey> stale = new ArrayList<>();
            for (EntryKey k : entries.keySet())
                if (k.model.equals(model) && k.id == id) stale.add(k);
            for (EntryKey k : stale) {
                Bbox b = entries.remove(k);
                if (b == null) continue;
                long x0 = cell(b.minX()), x1 = cell(b.maxX());
                long y0 = cell(b.minY()), y1 = cell(b.maxY());
                for (long x = x0; x <= x1; x++)
                    for (long y = y0; y <= y1; y++) {
                        CellKey ck = new CellKey(model, k.field, x, y);
                        Set<Integer> bucket = cells.get(ck);
                        if (bucket != null) {
                            bucket.remove(id);
                            if (bucket.isEmpty()) cells.remove(ck);
                        }
                    }
            }
        }

        @Override public synchronized Set<Integer> candidates(String model, String field, Bbox bbox) {
            if (saturated || model == null || field == null || bbox == null) return null;
            long x0 = cell(bbox.minX()), x1 = cell(bbox.maxX());
            long y0 = cell(bbox.minY()), y1 = cell(bbox.maxY());
            if ((x1 - x0 + 1) * (y1 - y0 + 1) > MAX_CELLS) return null;
            Set<Integer> out = new LinkedHashSet<>();
            for (long x = x0; x <= x1; x++)
                for (long y = y0; y <= y1; y++) {
                    Set<Integer> bucket = cells.get(new CellKey(model, field, x, y));
                    if (bucket != null) out.addAll(bucket);
                }
            return out;
        }

        @Override public synchronized void clear(String model, String field) {
            if (model == null || field == null) return;
            cells.keySet().removeIf(k -> k.model.equals(model) && k.field.equals(field));
            entries.keySet().removeIf(k -> k.model.equals(model) && k.field.equals(field));
            saturated = false;
        }

        @Override public synchronized void rebuild(Env env) {
            cells.clear();
            entries.clear();
            saturated = false;
            if (env == null || env.reg == null || env.store == null) return;
            setRegistry(env.reg);
            for (Map.Entry<String, Model> em : env.reg.models.entrySet()) {
                String model = em.getKey();
                Model def = em.getValue();
                if (def.abstractModel || def.transientModel) continue;
                List<FieldDef> geo = new ArrayList<>();
                for (FieldDef f : def.fields.values())
                    if (f.type == FieldType.GEOMETRY) geo.add(f);
                if (geo.isEmpty()) continue;
                Map<Integer, Map<String, Object>> all = env.store.getAllOfModel(model);
                Map<Integer, Map<String, Object>> rows = all != null ? all
                        : indexRows(env.store, model, env.store.ids(model));
                for (Map.Entry<Integer, Map<String, Object>> er : rows.entrySet()) {
                    Map<String, Object> row = new LinkedHashMap<>(er.getValue());
                    row.put("__model_def", def);
                    update(model, er.getKey(), row);
                }
            }
        }

        private static Map<Integer, Map<String, Object>> indexRows(Store store, String model,
                                                                   List<Integer> ids) {
            Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
            for (int id : ids) {
                Map<String, Object> row = store.get(model, id);
                if (row != null) out.put(id, row);
            }
            return out;
        }

        private void addCells(String model, String field, int id, Bbox b) {
            long x0 = cell(b.minX()), x1 = cell(b.maxX());
            long y0 = cell(b.minY()), y1 = cell(b.maxY());
            for (long x = x0; x <= x1; x++)
                for (long y = y0; y <= y1; y++) {
                    CellKey ck = new CellKey(model, field, x, y);
                    if (!cells.containsKey(ck) && cells.size() >= MAX_CELLS) {
                        saturated = true;
                        return;
                    }
                    cells.computeIfAbsent(ck, k -> new HashSet<>()).add(id);
                }
            entries.put(new EntryKey(model, field, id), b);
        }

        private long cell(double v) { return (long) Math.floor(v / cellSize); }

        private record CellKey(String model, String field, long x, long y) {}
        private record EntryKey(String model, String field, int id) {}
    }

    /**
     * Optional PostGIS-backed candidate index behind the same SPI. Never active
     * unless explicitly registered; widening on SQL errors keeps exact Java
     * evaluation authoritative and never requires PostGIS for normal runs.
     */
    final class PostgisSpatialIndex implements SpatialIndex {
        private final Store store;

        public PostgisSpatialIndex(Store store) {
            if (store == null) throw new IllegalArgumentException("store is required");
            this.store = store;
        }

        @Override public void update(String model, int id, Map<String, Object> row) { }
        @Override public void remove(String model, int id, Map<String, Object> row) { }
        @Override public void clear(String model, String field) { }
        @Override public void rebuild(Env env) { }

        @Override public Set<Integer> candidates(String model, String field, Bbox b) {
            if (model == null || field == null || b == null) return null;
            String p = field + "__";
            String sql = "SELECT id FROM jodoo_record WHERE model=? AND ("
                    + "(data::jsonb -> ?) IS NULL OR ("
                    + "(data::jsonb ->> ?)::double precision <= ? AND "
                    + "(data::jsonb ->> ?)::double precision <= ? AND "
                    + "(data::jsonb ->> ?)::double precision >= ? AND "
                    + "(data::jsonb ->> ?)::double precision >= ?))";
            List<Object> params = new ArrayList<>();
            params.add(model);
            params.add(p + "minx");
            params.add(p + "minx"); params.add(b.maxX());
            params.add(p + "miny"); params.add(b.maxY());
            params.add(p + "maxx"); params.add(b.minX());
            params.add(p + "maxy"); params.add(b.minY());
            try (Cursor c = store.cursor()) {
                if (c == null) return null;
                c.execute(sql, params.toArray());
                Set<Integer> out = new LinkedHashSet<>();
                List<Object> row;
                while ((row = c.fetchone()) != null)
                    if (row.get(0) instanceof Number n) out.add(n.intValue());
                return out;
            } catch (SQLException | IllegalArgumentException e) {
                return null;
            }
        }
    }
}
