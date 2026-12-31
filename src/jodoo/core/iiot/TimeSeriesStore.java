package jodoo.core.iiot;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Cursor;
import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R37 time-series SPI: bounded append-only bucketed series over the generic
 * {@link Store}, with an optional PostgreSQL/Timescale cursor implementation
 * behind the same SPI (never required for normal runs).
 */
public interface TimeSeriesStore {
    int MAX_QUERY = 1000;

    int append(Env env, int deviceId, int measureId, String ts, double value, String quality)
            throws Exception;

    /** Returns telemetry rows ordered by timestamp ascending, then id. */
    List<Map<String, Object>> query(Env env, int deviceId, int measureId,
                                    String from, String to, int limit) throws Exception;

    /** Removes telemetry strictly older than {@code beforeTs} through Env undo/commit. */
    int retain(Env env, String beforeTs) throws Exception;

    /** Aggregates raw samples into daily average rows with quality 'aggregated'. */
    int downsample(Env env, int deviceId, int measureId, int maxPoints) throws Exception;

    static Instant parseTs(String ts) {
        if (ts == null || ts.isBlank()) throw new IllegalArgumentException("timestamp is required");
        try { return Instant.parse(ts.trim()); }
        catch (RuntimeException ignored) { }
        try { return OffsetDateTime.parse(ts.trim()).toInstant(); }
        catch (RuntimeException e) { throw new IllegalArgumentException("invalid ISO timestamp: " + ts); }
    }

    static String bucket(Instant ts) {
        return ts.truncatedTo(ChronoUnit.HOURS).toString();
    }

    /** Default implementation storing bucketed rows through the ordinary ORM Env. */
    final class EnvTimeSeriesStore implements TimeSeriesStore {
        @Override public int append(Env env, int deviceId, int measureId, String ts,
                                    double value, String quality) throws Exception {
            if (!Double.isFinite(value))
                throw new IllegalArgumentException("non-finite telemetry value");
            Instant instant = parseTs(ts);
            String normalized = instant.toString();
            return env.create(IiotDefs.TELEMETRY, Map.of(
                    "device_id", deviceId, "measure_id", measureId,
                    "ts", normalized, "bucket", bucket(instant),
                    "value", value, "quality", quality == null ? "good" : quality,
                    "active", true));
        }

        @Override public List<Map<String, Object>> query(Env env, int deviceId, int measureId,
                                                         String from, String to, int limit)
                throws Exception {
            if (limit <= 0 || limit > MAX_QUERY)
                throw new IllegalArgumentException("limit must be 1.." + MAX_QUERY);
            Instant start = from == null ? null : parseTs(from);
            Instant end = to == null ? null : parseTs(to);
            List<Object> domain = new ArrayList<>();
            domain.add(List.of("device_id", "=", deviceId));
            domain.add(List.of("measure_id", "=", measureId));
            domain.add(List.of("active", "=", true));
            if (start != null) domain.add(List.of("ts", ">=", start.toString()));
            if (end != null) domain.add(List.of("ts", "<=", end.toString()));
            Query q = Query.of().domain(domain).order("ts asc, id asc");
            List<Map<String, Object>> rows = env.searchRead(IiotDefs.TELEMETRY, q,
                    List.of("device_id", "measure_id", "ts", "bucket", "value", "quality"));
            return rows.size() <= limit ? rows : new ArrayList<>(rows.subList(0, limit));
        }

        @Override public int retain(Env env, String beforeTs) throws Exception {
            String cutoff = parseTs(beforeTs).toString();
            List<Integer> ids = env.search(IiotDefs.TELEMETRY,
                    List.of(List.of("ts", "<", cutoff)));
            if (ids.isEmpty()) return 0;
            env.unlink(IiotDefs.TELEMETRY, ids);
            return ids.size();
        }

        @Override public int downsample(Env env, int deviceId, int measureId, int maxPoints)
                throws Exception {
            if (maxPoints < 1 || maxPoints > MAX_QUERY)
                throw new IllegalArgumentException("invalid maxPoints");
            List<Map<String, Object>> rows = query(env, deviceId, measureId, null, null, MAX_QUERY);
            if (rows.size() <= maxPoints) return 0;
            Map<String, List<Double>> groups = new LinkedHashMap<>();
            Map<String, String> stamps = new LinkedHashMap<>();
            for (Map<String, Object> row : rows) {
                String ts = String.valueOf(row.get("ts"));
                String day = parseTs(ts).truncatedTo(ChronoUnit.DAYS).toString();
                groups.computeIfAbsent(day, k -> new ArrayList<>())
                        .add(((Number) row.get("value")).doubleValue());
                stamps.putIfAbsent(day, ts);
            }
            List<Integer> rawIds = new ArrayList<>();
            for (Map<String, Object> row : rows) rawIds.add(((Number) row.get("id")).intValue());
            env.unlink(IiotDefs.TELEMETRY, rawIds);
            for (Map.Entry<String, List<Double>> e : groups.entrySet()) {
                java.math.BigDecimal sum = java.math.BigDecimal.ZERO;
                for (double v : e.getValue()) sum = sum.add(DecimalMath.of(v));
                double avg = sum.divide(java.math.BigDecimal.valueOf(e.getValue().size()),
                        DecimalMath.MAX_DIGITS, java.math.RoundingMode.HALF_UP).doubleValue();
                append(env, deviceId, measureId, stamps.get(e.getKey()), avg, "aggregated");
            }
            return rawIds.size();
        }
    }

    /**
     * Optional PostgreSQL/Timescale candidate reader behind the same SPI.
     * Uses parameterised JSONB predicates and never requires TimescaleDB;
     * writes still go through {@link EnvTimeSeriesStore} for ACL and undo.
     */
    final class PostgresTimescaleStore implements TimeSeriesStore {
        private final EnvTimeSeriesStore delegate = new EnvTimeSeriesStore();
        private final Store store;

        public PostgresTimescaleStore(Store store) {
            if (store == null) throw new IllegalArgumentException("store is required");
            this.store = store;
        }

        @Override public int append(Env env, int deviceId, int measureId, String ts,
                                    double value, String quality) throws Exception {
            return delegate.append(env, deviceId, measureId, ts, value, quality);
        }

        @Override public List<Map<String, Object>> query(Env env, int deviceId, int measureId,
                                                         String from, String to, int limit)
                throws Exception {
            if (limit <= 0 || limit > MAX_QUERY)
                throw new IllegalArgumentException("limit must be 1.." + MAX_QUERY);
            String sql = "SELECT id, data FROM jodoo_record WHERE model=? "
                    + "AND (data::jsonb ->> ?)::double precision = ? "
                    + "AND (data::jsonb ->> ?)::double precision = ? "
                    + "AND (data::jsonb ->> ?) >= ? AND (data::jsonb ->> ?) <= ?";
            Instant start = from == null ? Instant.EPOCH : parseTs(from);
            Instant end = to == null ? Instant.now().plusSeconds(86400) : parseTs(to);
            try (Cursor c = store.cursor()) {
                if (c == null) return delegate.query(env, deviceId, measureId, from, to, limit);
                c.execute(sql, IiotDefs.TELEMETRY, "device_id", deviceId,
                        "measure_id", measureId, "ts", start.toString(),
                        "ts", end.toString());
                List<Map<String, Object>> out = new ArrayList<>();
                List<Object> row;
                while ((row = c.fetchone()) != null && out.size() < limit) {
                    if (!(row.get(1) instanceof CharSequence json)) continue;
                    Object parsed = Json.parse(json.toString());
                    if (parsed instanceof Map<?, ?> m) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> e : m.entrySet())
                            copy.put(String.valueOf(e.getKey()), e.getValue());
                        copy.put("id", row.get(0));
                        out.add(copy);
                    }
                }
                out.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("ts")))
                        .thenComparingInt(r -> ((Number) r.get("id")).intValue()));
                return out;
            } catch (Exception e) {
                return delegate.query(env, deviceId, measureId, from, to, limit);
            }
        }

        @Override public int retain(Env env, String beforeTs) throws Exception {
            return delegate.retain(env, beforeTs);
        }

        @Override public int downsample(Env env, int deviceId, int measureId, int maxPoints)
                throws Exception {
            return delegate.downsample(env, deviceId, measureId, maxPoints);
        }
    }
}
