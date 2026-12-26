import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.ParallelMethods;
import jodoo.core.store.MemoryStore;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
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

    private static String fmt(String pattern, Object... args) {
        return String.format(Locale.ROOT, pattern, args);
    }

    /** Writes the same measured medians as a self-contained, dependency-free SVG. */
    private static void writeSvg(List<Result> results, int cores, int shards) throws Exception {
        int width = 960;
        int height = 620;
        int left = 250;
        int right = 170;
        int top = 160;
        int bar = 34;
        int gap = 16;
        double max = results.stream().mapToDouble(Result::medianMs).max().orElse(1.0);
        double scale = (width - left - right) / max;
        String[] colors = {"#94a3b8", "#2563eb", "#0891b2", "#7c3aed",
                "#64748b", "#cbd5e1", "#a1a1aa"};
        StringBuilder s = new StringBuilder();
        s.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ")
                .append(width).append(' ').append(height).append("\" width=\"").append(width)
                .append("\" height=\"").append(height)
                .append("\" role=\"img\" aria-label=\"jodoo in-process parallel benchmark\">\n");
        s.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n");
        s.append("<text x=\"32\" y=\"42\" font-family=\"sans-serif\" font-size=\"22\" "
                + "font-weight=\"bold\" fill=\"#0f172a\">"
                + "jodoo in-process parallel primitives</text>\n");
        s.append("<text x=\"32\" y=\"68\" font-family=\"monospace\" font-size=\"13\" fill=\"#475569\">")
                .append(fmt("JDK %s, %d logical CPUs, MemoryStore, %d orders, shards=%d, warmup=%d, median of %d",
                        System.getProperty("java.version"), cores, ORDERS, shards, WARMUP, ROUNDS))
                .append("</text>\n");
        s.append("<text x=\"32\" y=\"90\" font-family=\"monospace\" font-size=\"13\" fill=\"#475569\">")
                .append("Identical work per path. jodoo-only, no Odoo target. One-off microbenchmark, not a production SLA.")
                .append("</text>\n");
        s.append("<text x=\"32\" y=\"112\" font-family=\"monospace\" font-size=\"13\" fill=\"#b45309\">")
                .append("Not comparable with the fair-DB 10x single-request latency figures in section 3.")
                .append("</text>\n");

        int axis = (int) (Math.ceil(max / 10) * 10);
        for (int tick = 0; tick <= axis; tick += 10) {
            int x = left + (int) (tick * scale);
            s.append("<line x1=\"").append(x).append("\" y1=\"").append(top - 20)
                    .append("\" x2=\"").append(x).append("\" y2=\"")
                    .append(top + results.size() * (bar + gap))
                    .append("\" stroke=\"#e2e8f0\" stroke-width=\"1\"/>\n");
            s.append("<text x=\"").append(x).append("\" y=\"").append(top - 26)
                    .append("\" font-family=\"monospace\" font-size=\"11\" fill=\"#94a3b8\" "
                            + "text-anchor=\"middle\">").append(tick).append("</text>\n");
        }
        s.append("<text x=\"").append(left + (int) (axis * scale) + 8)
                .append("\" y=\"").append(top - 26)
                .append("\" font-family=\"monospace\" font-size=\"11\" fill=\"#94a3b8\">ms</text>\n");

        double serial = results.get(0).medianMs();
        for (int i = 0; i < results.size(); i++) {
            Result r = results.get(i);
            int y = top + i * (bar + gap);
            double w = r.medianMs() * scale;
            if (i == 5)
                s.append("<line x1=\"32\" y1=\"").append(y - 9).append("\" x2=\"")
                        .append(width - 32).append("\" y2=\"").append(y - 9)
                        .append("\" stroke=\"#cbd5e1\" stroke-dasharray=\"4 4\"/>\n");
            s.append("<text x=\"").append(left - 12).append("\" y=\"").append(y + bar / 2 + 5)
                    .append("\" font-family=\"monospace\" font-size=\"13\" fill=\"#334155\" "
                            + "text-anchor=\"end\">").append(r.name()).append("</text>\n");
            s.append("<rect x=\"").append(left).append("\" y=\"").append(y)
                    .append("\" width=\"").append(fmt("%.1f", Math.max(w, 2.0)))
                    .append("\" height=\"").append(bar).append("\" rx=\"3\" fill=\"")
                    .append(colors[i]).append("\"/>\n");
            String note = fmt("%.3f ms", r.medianMs());
            if (!r.name().startsWith("light_"))
                note += fmt("  %.2fx", serial / r.medianMs());
            s.append("<text x=\"").append(fmt("%.1f", left + w + 10))
                    .append("\" y=\"").append(y + bar / 2 + 5)
                    .append("\" font-family=\"monospace\" font-size=\"12\" fill=\"#0f172a\">")
                    .append(note).append("</text>\n");
        }
        int foot = top + results.size() * (bar + gap) + 40;
        s.append("<text x=\"32\" y=\"").append(foot)
                .append("\" font-family=\"monospace\" font-size=\"12\" fill=\"#475569\">")
                .append("Mode 1 = shards (batch transactions); mode 2 = tasks (steps inside one transaction).")
                .append("</text>\n");
        s.append("<text x=\"32\" y=\"").append(foot + 22)
                .append("\" font-family=\"monospace\" font-size=\"12\" fill=\"#475569\">")
                .append("Below the dashed line: adaptive probe on trivial subtasks, which stays on the calling thread.")
                .append("</text>\n");
        s.append("<text x=\"32\" y=\"").append(foot + 44)
                .append("\" font-family=\"monospace\" font-size=\"12\" fill=\"#475569\">")
                .append("Generated by scripts/bench_parallel.sh from its latest measured run.")
                .append("</text>\n");
        s.append("</svg>\n");
        Files.writeString(Paths.get("docs/benchmark-parallel.svg"), s.toString());
        System.out.println("Wrote docs/benchmark-parallel.svg");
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
        writeSvg(results, cores, shards);
    }
}
