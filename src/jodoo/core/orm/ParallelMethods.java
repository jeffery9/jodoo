package jodoo.core.orm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Explicit opt-in parallel execution of one model business method over disjoint
 * record shards. Every shard gets a fresh {@link Env} pinned to the caller's
 * registry generation and carrying the caller's uid, ACL and context, plus its
 * own transaction boundary. No shard commits before all shards have finished;
 * when any shard fails, all shards roll back and the original exception is
 * rethrown. {@code Env.invoke} and the ordered method chain are unchanged.
 *
 * <p>{@link #tasks} is the complementary, side-effect-free primitive for steps
 * inside one transaction: it fans out independent pure computations or reads and
 * leaves every write to the calling thread's single transaction. Dispatch is
 * adaptive: the first item runs on the calling thread as a cost probe, and the
 * remaining items are forked only when that cost exceeds the measured fork
 * overhead, so trivial subtasks never pay for a worker pool.</p>
 */
public final class ParallelMethods {
    private static final String ROLLBACK_MESSAGE = "parallel shards rolled back";
    /** Measured per-shard fork and barrier overhead is about 220 microseconds. */
    private static final long MIN_TASK_NANOS = 250_000L;

    /** Body of one shard; receives a private environment and its disjoint id slice. */
    @FunctionalInterface
    public interface Shard<T> {
        T run(Env env, List<Integer> ids) throws Exception;
    }

    /** One independent, side-effect-free subtask inside the caller's transaction. */
    @FunctionalInterface
    public interface Task<T, R> {
        R run(T item) throws Exception;
    }

    private ParallelMethods() {}

    /**
     * Runs {@code body} on at most {@code shards} disjoint contiguous id ranges.
     * Results are returned in shard order, which follows the original id order.
     */
    public static <T> List<T> shards(Env env, List<Integer> ids, int shards, Shard<T> body)
            throws Exception {
        if (env == null || ids == null || body == null)
            throw new IllegalArgumentException("env, ids and body are required");
        if (shards < 1) throw new IllegalArgumentException("shards must be positive");
        if (ids.isEmpty()) return List.of();
        List<Integer> pinned = List.copyOf(ids);
        int count = Math.min(Math.min(shards, pinned.size()),
                Math.max(1, Runtime.getRuntime().availableProcessors()));

        CountDownLatch finished = new CountDownLatch(count);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicLong threadIndex = new AtomicLong();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "jodoo-shard-" + threadIndex.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        ExecutorService pool = new ThreadPoolExecutor(count, count, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), factory);
        try {
            List<Callable<T>> tasks = new ArrayList<>(count);
            for (int s = 0; s < count; s++) {
                int from = s * pinned.size() / count;
                int to = (s + 1) * pinned.size() / count;
                List<Integer> slice = List.copyOf(pinned.subList(from, to));
                tasks.add(() -> {
                    Env child = new Env(env.reg, env.store, env.uid, env.acl)
                            .withContext(env.context());
                    child.beginTransaction();
                    T value = null;
                    try {
                        value = body.run(child, slice);
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    } finally {
                        // Publish the failure before releasing the barrier so no peer can commit.
                        if (Thread.currentThread().isInterrupted())
                            failure.compareAndSet(null,
                                    new InterruptedException("parallel shard interrupted"));
                        finished.countDown();
                    }
                    try {
                        finished.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        failure.compareAndSet(null, e);
                    }
                    Throwable problem = failure.get();
                    if (problem != null) {
                        child.rollbackTransaction();
                        throw new IllegalStateException(ROLLBACK_MESSAGE, problem);
                    }
                    child.commitTransaction();
                    return value;
                });
            }
            List<Future<T>> futures = pool.invokeAll(tasks);
            List<T> out = new ArrayList<>(count);
            for (Future<T> f : futures) {
                try { out.add(f.get()); }
                catch (ExecutionException e) { throw rethrow(e.getCause()); }
            }
            return Collections.unmodifiableList(out);
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Runs independent pure-computation subtasks, returning results in input order.
     * The first item is a probe on the calling thread; only when it exceeds the
     * dispatch overhead are the remaining items forked onto worker threads.
     */
    public static <T, R> List<R> tasks(List<T> items, Task<T, R> body) throws Exception {
        if (items == null || body == null)
            throw new IllegalArgumentException("items and body are required");
        if (items.isEmpty()) return List.of();
        List<T> pinned = List.copyOf(items);
        List<R> out = new ArrayList<>(pinned.size());
        long started = System.nanoTime();
        R first = body.run(pinned.get(0));
        long probeNanos = System.nanoTime() - started;
        out.add(first);
        if (pinned.size() == 1) return Collections.unmodifiableList(out);

        int workers = Math.min(pinned.size() - 1,
                Runtime.getRuntime().availableProcessors() - 1);
        if (probeNanos < MIN_TASK_NANOS || workers < 1) {
            for (int i = 1; i < pinned.size(); i++) out.add(body.run(pinned.get(i)));
            return Collections.unmodifiableList(out);
        }
        AtomicLong threadIndex = new AtomicLong();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "jodoo-task-" + threadIndex.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        ExecutorService pool = new ThreadPoolExecutor(workers, workers, 0L,
                TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), factory);
        try {
            List<Callable<R>> pending = new ArrayList<>(pinned.size() - 1);
            for (int i = 1; i < pinned.size(); i++) {
                T item = pinned.get(i);
                pending.add(() -> body.run(item));
            }
            for (Future<R> f : pool.invokeAll(pending)) {
                try { out.add(f.get()); }
                catch (ExecutionException e) { throw rethrow(e.getCause()); }
            }
            return Collections.unmodifiableList(out);
        } finally {
            pool.shutdownNow();
        }
    }

    private static Exception rethrow(Throwable cause) {
        if (cause instanceof IllegalStateException e && ROLLBACK_MESSAGE.equals(e.getMessage())
                && e.getCause() != null) cause = e.getCause();
        if (cause instanceof Exception e) return e;
        if (cause instanceof Error e) throw e;
        return new IllegalStateException("parallel shard failed", cause);
    }
}
