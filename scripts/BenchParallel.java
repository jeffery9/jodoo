import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.ParallelMethods;
import jodoo.core.store.MemoryStore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/**
 * One-off in-process microbenchmark for the two parallel primitives. This is a
 * jodoo-only comparison of execution paths on identical work; it never
 * compares against Odoo and is not part of the fair-DB benchmark in
 * docs/BENCHMARK.md sections 1-5.
 */
public class BenchParallel {
    private static final int ORDERS = 64;
    private static final int WARMUP = 3;
    private static final int ROUNDS = 7;
    private static final LongAdder SINK = new LongAdder();

    @FunctionalInterface
    interface Path {
        void run(Env env, List<Integer> ids, int shards) throws Exception;
    }

    private record Result(String name, double medianMs) {}

    private static long heavy(int seed) {
        long acc = seed;
        for (int i = 1; i < 200000; i++) acc += (acc * 31 + i) % 1000003L;
        return acc;
    }

    private static Registry registry() {
        return new RegistryManager(List.of(ModelDef.define("bench", "bench.order")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("draft", "confirmed").defaultValue("draft").build())
                .method("action_confirm", (c, a) -> {
                    Env.of(c.env).write(c.model.name, c.ids, Map.of("state", "confirmed"));
                    return "confirmed";
                })
                .build())).current();
    }

    private static Env fresh(List<Integer> ids) throws Exception {
        Env env = new Env(registry(), new MemoryStore());
        ids.clear();
        for (int i = 0; i < ORDERS; i++)
            ids.add(env.create("bench.order", Map.of("name", "o" + i)));
        return env;
    }

    private static void check(Env env, List<Integer> ids, boolean confirmed) {
        String expected = confirmed ? "confirmed" : "draft";
        for (int id : ids) {
            String state = String.valueOf(env.read("bench.order", id, "state"));
            if (!expected.equals(state))
                throw new IllegalStateException("expected " + expected + " but was " + state);
        }
    }

    private static Result measure(String name, Path path, int shards,
                                  boolean confirmed) throws Exception {
        for (int w = 0; w < WARMUP; w++) {
            List<Integer> ids = new ArrayList<>();
            Env env = fresh(ids);
            path.run(env, ids, shards);
        }
        long[] times = new long[ROUNDS];
        for (int r = 0; r < ROUNDS; r++) {
            List<Integer> ids = new ArrayList<>();
            Env env = fresh(ids);
            long started = System.nanoTime();
            path.run(env, ids, shards);
            times[r] = System.nanoTime() - started;
            check(env, ids, confirmed);
        }
        Arrays.sort(times);
        return new Result(name, times[ROUNDS / 2] / 1e6);
    }

    public static void main(String[] args) throws Exception {
        int cores = Runtime.getRuntime().availableProcessors();
        int shards = Math.min(8, cores);
        List<Result> results = new ArrayList<>();

        results.add(measure("serial", (env, ids, s) -> {
            for (int id : ids) SINK.add(heavy(id));
            env.invoke("bench.order", ids, "action_confirm");
        }, shards, true));

        results.add(measure("mode1_shards", (env, ids, s) ->
                ParallelMethods.shards(env, ids, s, (child, slice) -> {
                    for (int id : slice) SINK.add(heavy(id));
                    return child.invoke("bench.order", slice, "action_confirm");
                }), shards, true));

        results.add(measure("mode2_tasks", (env, ids, s) -> {
            ParallelMethods.tasks(ids, BenchParallel::heavy).forEach(SINK::add);
            env.invoke("bench.order", ids, "action_confirm");
        }, shards, true));

        results.add(measure("combo_shards_tasks", (env, ids, s) ->
                ParallelMethods.shards(env, ids, s, (child, slice) -> {
                    ParallelMethods.tasks(slice, BenchParallel::heavy).forEach(SINK::add);
                    return child.invoke("bench.order", slice, "action_confirm");
                }), shards, true));

        results.add(measure("rollback_shards", (env, ids, s) -> {
            int failing = ids.get(ids.size() - 1);
            try {
                ParallelMethods.shards(env, ids, s, (child, slice) -> {
                    for (int id : slice) SINK.add(heavy(id));
                    child.invoke("bench.order", slice, "action_confirm");
                    if (slice.contains(failing)) throw new IllegalStateException("bench rollback");
                    return "ok";
                });
                throw new IllegalStateException("rollback path did not fail");
            } catch (IllegalStateException e) {
                if (!"bench rollback".equals(e.getMessage())) throw e;
            }
        }, shards, false));

        results.add(measure("light_serial", (env, ids, s) -> {
            for (int id : ids) SINK.add(id * 2L);
            env.invoke("bench.order", ids, "action_confirm");
        }, shards, true));

        results.add(measure("light_tasks", (env, ids, s) -> {
            ParallelMethods.tasks(ids, id -> id * 2L).forEach(SINK::add);
            env.invoke("bench.order", ids, "action_confirm");
        }, shards, true));

        System.out.println("# In-process parallel primitives (jodoo-only, one-off microbenchmark)");
        System.out.println();
        System.out.println("Environment: JDK " + System.getProperty("java.version")
                + ", " + cores + " logical CPUs, MemoryStore, " + ORDERS + " orders, shards="
                + shards + ", warmup=" + WARMUP + ", rounds=" + ROUNDS + ", median of "
                + ROUNDS + " runs; identical work in every path, no Odoo target.");
        System.out.println();
        System.out.println("| Path | Median ms | Speedup vs serial |");
        System.out.println("| :--- | ---: | ---: |");
        double serial = results.get(0).medianMs();
        for (Result r : results) {
            String speedup = r.name().startsWith("light_") ? "-"
                    : String.format("%.2fx", serial / r.medianMs());
            System.out.printf("| %s | %.3f | %s |%n", r.name(), r.medianMs(), speedup);
        }
        double lightSerial = results.get(5).medianMs();
        System.out.printf("%nAdaptive overhead: light_tasks / light_serial = %.2fx%n",
                results.get(6).medianMs() / lightSerial);
        System.out.println("sink=" + SINK.sum());
    }
}
