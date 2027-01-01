package jodoo.host;

import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-JDK, file-backed {@link Store} for running several jodoo OS processes
 * against one shared store directory. Each model keeps a JSON row map and a
 * sequence counter; mutations are serialized across processes by an exclusive
 * {@link FileLock} and published by atomic file replacement.
 *
 * <p>Reads use a cache-backed immutable snapshot validated by file mtime/size,
 * so browse and view loading never take file locks or copy the whole table.</p>
 *
 * <p>Host-side adapter only (outside production {@code src/}); production
 * deployments with a real database should compose {@code JdbcStore} instead.</p>
 */
public final class FileStore implements Store {
    private final Path root;
    private final ConcurrentHashMap<String, Object> localLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Cached> cache = new ConcurrentHashMap<>();

    public FileStore(Path root) throws IOException {
        if (root == null) throw new IllegalArgumentException("store directory is required");
        Files.createDirectories(root);
        this.root = root.toAbsolutePath().normalize();
    }

    public Path root() { return root; }

    @Override
    public Map<String, Object> get(String model, int id) {
        Map<String, Object> row = snapshot(model).rows.get(id);
        return row == null ? null : new LinkedHashMap<>(row);
    }

    @Override
    public Object getField(String model, int id, String field) {
        Map<String, Object> row = snapshot(model).rows.get(id);
        return row == null ? null : row.get(field);
    }

    @Override
    public Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
        Map<Integer, Map<String, Object>> rows = snapshot(model).rows;
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        for (int id : ids) {
            Map<String, Object> row = rows.get(id);
            out.put(id, row == null ? null : new LinkedHashMap<>(row));
        }
        return out;
    }

    @Override
    public Map<Integer, Map<String, Object>> getAllOfModel(String model) {
        return snapshot(model).rows;
    }

    @Override
    public boolean immutableRows() { return true; }

    @Override
    public List<Integer> ids(String model) {
        List<Integer> out = new ArrayList<>(snapshot(model).rows.keySet());
        out.sort(Integer::compareTo);
        return out;
    }

    @Override
    public void put(String model, int id, Map<String, Object> row) {
        withLock(model, (state, data) -> {
            state.rows.put(id, immutableCopy(row));
            state.seq = Math.max(state.seq, id);
            save(data, state);
            return null;
        });
    }

    @Override
    public int nextId(String model) {
        return withLock(model, (state, data) -> {
            state.seq++;
            save(data, state);
            return state.seq;
        });
    }

    @Override
    public void delete(String model, int id) {
        withLock(model, (state, data) -> {
            state.rows.remove(id);
            save(data, state);
            return null;
        });
    }

    private static final class State {
        final Map<Integer, Map<String, Object>> rows;
        int seq;
        State(Map<Integer, Map<String, Object>> rows, int seq) { this.rows = rows; this.seq = seq; }
    }

    private record Cached(long mtimeNanos, long size, Map<Integer, Map<String, Object>> rows, int seq) {}

    @FunctionalInterface
    private interface Op<T> { T run(State state, Path data) throws IOException; }

    private void checkModel(String model) {
        if (model == null || !model.matches("[a-z][a-z0-9_.]*"))
            throw new IllegalArgumentException("invalid store model: " + model);
    }

    /** Lock-free read snapshot; reloads under the model lock only when the file changed. */
    private Cached snapshot(String model) {
        checkModel(model);
        Path data = root.resolve(model + ".json");
        try {
            long mtime = mtimeNanos(data);
            long size = size(data);
            Cached cached = cache.get(model);
            if (cached != null && cached.mtimeNanos() == mtime && cached.size() == size)
                return cached;
            return withLock(model, (state, ignored) ->
                    new Cached(mtimeNanos(data), size(data),
                            Collections.unmodifiableMap(new LinkedHashMap<>(state.rows)), state.seq));
        } catch (IOException e) {
            throw new IllegalStateException("file store read failed for " + model, e);
        }
    }

    private <T> T withLock(String model, Op<T> op) {
        checkModel(model);
        synchronized (localLocks.computeIfAbsent(model, k -> new Object())) {
            Path lock = root.resolve(model + ".lock");
            Path data = root.resolve(model + ".json");
            try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE,
                    StandardOpenOption.READ, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                return op.run(loadState(model, data), data);
            } catch (IOException e) {
                throw new IllegalStateException("file store operation failed for " + model, e);
            }
        }
    }

    /** Returns a mutable copy of the current cached snapshot, or loads it from disk. */
    private State loadState(String model, Path data) throws IOException {
        long mtime = mtimeNanos(data);
        long size = size(data);
        Cached cached = cache.get(model);
        if (cached != null && cached.mtimeNanos() == mtime && cached.size() == size)
            return new State(new LinkedHashMap<>(cached.rows()), cached.seq());
        State loaded = load(data);
        cache.put(model, new Cached(mtime, size, loaded.rows, loaded.seq));
        return new State(new LinkedHashMap<>(loaded.rows), loaded.seq);
    }

    private static long mtimeNanos(Path data) throws IOException {
        return Files.isRegularFile(data)
                ? Files.getLastModifiedTime(data).to(java.util.concurrent.TimeUnit.NANOSECONDS) : 0L;
    }

    private static long size(Path data) throws IOException {
        return Files.isRegularFile(data) ? Files.size(data) : 0L;
    }

    private static State load(Path data) throws IOException {
        if (!Files.isRegularFile(data)) return new State(Collections.emptyMap(), 0);
        String text = Files.readString(data, StandardCharsets.UTF_8);
        Map<String, Object> map = text.isBlank() ? new LinkedHashMap<>() : Json.object(text);
        Object seq = map.get("_seq");
        int last = seq instanceof Number n ? n.intValue() : 0;
        Map<Integer, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if ("_seq".equals(e.getKey())) continue;
            if (e.getValue() instanceof Map<?, ?> m) {
                rows.put(Integer.parseInt(e.getKey()), immutableCopy(m));
            }
        }
        return new State(Collections.unmodifiableMap(rows), last);
    }

    private void save(Path data, State state) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, Map<String, Object>> e : state.rows.entrySet())
            out.put(String.valueOf(e.getKey()), e.getValue());
        out.put("_seq", state.seq);
        byte[] bytes = Json.stringify(out).getBytes(StandardCharsets.UTF_8);
        Path tmp = data.resolveSibling(data.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, data, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, data, StandardCopyOption.REPLACE_EXISTING);
        }
        cache.put(modelOf(data),
                new Cached(mtimeNanos(data), size(data), Collections.unmodifiableMap(new LinkedHashMap<>(state.rows)), state.seq));
    }

    private String modelOf(Path data) {
        String name = data.getFileName().toString();
        return name.substring(0, name.length() - 5);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> immutableCopy(Map<?, ?> m) {
        return Collections.unmodifiableMap(new LinkedHashMap<>((Map<String, Object>) m));
    }
}
