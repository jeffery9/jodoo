package jodoo.host;

import jodoo.core.runtime.Json;
import jodoo.core.runtime.Store;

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
        return withLock(model, (state, data) -> {
            Object row = state.rows.get(String.valueOf(id));
            return row instanceof Map<?, ?> m ? new LinkedHashMap<>(cast(m)) : null;
        });
    }

    @Override
    public void put(String model, int id, Map<String, Object> row) {
        withLock(model, (state, data) -> {
            state.rows.put(String.valueOf(id), new LinkedHashMap<>(row));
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
    public List<Integer> ids(String model) {
        return withLock(model, (state, data) -> {
            List<Integer> out = new ArrayList<>();
            for (String key : state.rows.keySet()) out.add(Integer.parseInt(key));
            out.sort(Integer::compareTo);
            return out;
        });
    }

    @Override
    public void delete(String model, int id) {
        withLock(model, (state, data) -> {
            state.rows.remove(String.valueOf(id));
            save(data, state);
            return null;
        });
    }

    private static final class State {
        final Map<String, Object> rows;
        int seq;
        State(Map<String, Object> rows, int seq) { this.rows = rows; this.seq = seq; }
    }

    private record Cached(long mtimeNanos, long size, Map<String, Object> rows, int seq) {}

    @FunctionalInterface
    private interface Op<T> { T run(State state, Path data) throws IOException; }

    private <T> T withLock(String model, Op<T> op) {
        if (model == null || !model.matches("[a-z][a-z0-9_.]*"))
            throw new IllegalArgumentException("invalid store model: " + model);
        synchronized (localLocks.computeIfAbsent(model, k -> new Object())) {
            Path lock = root.resolve(model + ".lock");
            Path data = root.resolve(model + ".json");
            try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE,
                    StandardOpenOption.READ, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                State state = loadCached(model, data);
                return op.run(state, data);
            } catch (IOException e) {
                throw new IllegalStateException("file store operation failed for " + model, e);
            }
        }
    }

    /** Returns a cache-backed snapshot invalidated by cross-process file mtime/size changes. */
    private State loadCached(String model, Path data) throws IOException {
        long mtime = Files.isRegularFile(data)
                ? Files.getLastModifiedTime(data).to(java.util.concurrent.TimeUnit.NANOSECONDS) : 0L;
        long size = Files.isRegularFile(data) ? Files.size(data) : 0L;
        Cached cached = cache.get(model);
        if (cached != null && cached.mtimeNanos() == mtime && cached.size() == size)
            return new State(new LinkedHashMap<>(cached.rows()), cached.seq());
        State loaded = load(data);
        cache.put(model, new Cached(mtime, size, new LinkedHashMap<>(loaded.rows), loaded.seq));
        return loaded;
    }

    private static State load(Path data) throws IOException {
        if (!Files.isRegularFile(data)) return new State(new LinkedHashMap<>(), 0);
        String text = Files.readString(data, StandardCharsets.UTF_8);
        Map<String, Object> map = text.isBlank() ? new LinkedHashMap<>() : Json.object(text);
        Object seq = map.get("_seq");
        int last = seq instanceof Number n ? n.intValue() : 0;
        Map<String, Object> rows = new LinkedHashMap<>(map);
        rows.remove("_seq");
        return new State(rows, last);
    }

    private void save(Path data, State state) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>(state.rows);
        out.put("_seq", state.seq);
        byte[] bytes = Json.stringify(out).getBytes(StandardCharsets.UTF_8);
        Path tmp = data.resolveSibling(data.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, data, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, data, StandardCopyOption.REPLACE_EXISTING);
        }
        cache.remove(data.getFileName().toString().replaceFirst("\\.json$", ""));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> m) { return (Map<String, Object>) m; }
}
