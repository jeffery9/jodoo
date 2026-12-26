package jodoo.core.test;

import jodoo.core.store.Json;
import jodoo.core.module.AddonPackage;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Zero-dependency JUnit-style runner.
 * Build: javac -d out src/jodoo/core/*.java && javac -d out-test -cp out $(find test -name '*.java')
 * Run:   java -cp out:out-test jodoo.core.test.TestRunner [--filter TEXT] [--json FILE] [--list] [--quiet]
 */
public final class TestRunner {
    private record Case(String className, String method, boolean passed, String error, long millis) {}

    public static void main(String[] args) throws Exception {
        String filter = "";
        String jsonPath = null;
        boolean list = false, quiet = false, stack = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--filter" -> filter = args[++i].toLowerCase();
                case "--json" -> jsonPath = args[++i];
                case "--list" -> list = true;
                case "--quiet" -> quiet = true;
                case "--stack" -> stack = true;
                default -> throw new IllegalArgumentException("unknown option: " + args[i]);
            }
        }

        List<Method> cases = discover(filter);
        if (list) {
            for (Method m : cases) System.out.println(m.getDeclaringClass().getSimpleName() + "." + m.getName());
            return;
        }

        List<Case> results = new ArrayList<>();
        for (Method m : cases) {
            long start = System.nanoTime();
            String error = null;
            Object instance = null;
            try {
                instance = m.getDeclaringClass().getDeclaredConstructor().newInstance();
                for (Method before : m.getDeclaringClass().getDeclaredMethods())
                    if (before.isAnnotationPresent(Before.class)) before.invoke(instance);
                m.invoke(instance);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                error = cause.getClass().getName() + ": " + cause.getMessage();
                if (stack) {
                    System.out.println("  " + m.getDeclaringClass().getSimpleName() + "." + m.getName());
                    for (StackTraceElement frame : cause.getStackTrace())
                        System.out.println("    at " + frame);
                    if (cause.getCause() != null) {
                        System.out.println("  caused by " + cause.getCause());
                        for (StackTraceElement frame : cause.getCause().getStackTrace())
                            System.out.println("    at " + frame);
                    }
                }
                if (!quiet) {
                    StackTraceElement site = null;
                    for (StackTraceElement frame : cause.getStackTrace()) {
                        if (frame.getClassName().startsWith("jodoo.core.")
                                && !frame.getClassName().endsWith(".Assert")) {
                            site = frame;
                            break;
                        }
                    }
                    if (site == null && cause.getStackTrace().length > 0)
                        site = cause.getStackTrace()[0];
                    if (site != null) error += " @ " + site;
                }
            } catch (Throwable t) {
                error = t.getClass().getName() + ": " + t.getMessage();
            } finally {
                if (instance != null) {
                    for (Method after : m.getDeclaringClass().getDeclaredMethods())
                        if (after.isAnnotationPresent(After.class)) {
                            try { after.invoke(instance); }
                            catch (Throwable t) {
                                if (error == null) error = "teardown: " + t;
                            }
                        }
                }
            }
            long millis = Math.max(1, (System.nanoTime() - start) / 1_000_000);
            results.add(new Case(m.getDeclaringClass().getSimpleName(), m.getName(), error == null, error, millis));
            if (!quiet || error != null)
                System.out.printf("%s %-42s %4d ms%s%n",
                        error == null ? "PASS" : "FAIL",
                        m.getDeclaringClass().getSimpleName() + "." + m.getName(),
                        millis,
                        error == null ? "" : "  -> " + error);
        }

        long passed = results.stream().filter(Case::passed).count();
        long failed = results.size() - passed;
        long totalMs = results.stream().mapToLong(Case::millis).sum();
        System.out.printf("%nRESULT: %d PASS / %d FAIL (%d cases, %d ms)%n",
                passed, failed, results.size(), totalMs);

        if (jsonPath != null) writeReport(jsonPath, results, passed, failed, totalMs);
        if (failed > 0) System.exit(1);
    }

    private static List<Method> discover(String filter) {
        List<Class<?>> classes = new ArrayList<>(TestSuite.CLASSES);
        for (String addon : AddonPackage.testAddons()) {
            for (String path : AddonPackage.tests(addon).java()) {
                String relative = path.substring("tests/java/".length(),
                        path.length() - ".java".length());
                String fqn = relative.replace('/', '.');
                try {
                    classes.add(Class.forName(fqn));
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException("missing compiled addon test class: " + fqn, e);
                }
            }
        }
        List<Method> out = new ArrayList<>();
        for (Class<?> cls : classes) {
            List<Method> methods = new ArrayList<>();
            for (Method m : cls.getDeclaredMethods())
                if (m.isAnnotationPresent(Test.class)) methods.add(m);
            methods.sort(Comparator.comparing(Method::getName));
            for (Method m : methods) {
                String id = cls.getSimpleName() + "." + m.getName();
                if (filter.isEmpty() || id.toLowerCase().contains(filter)
                        || cls.getSimpleName().toLowerCase().contains(filter)
                        || m.getName().toLowerCase().contains(filter)) out.add(m);
            }
        }
        return out;
    }

    private static void writeReport(String path, List<Case> results, long passed, long failed, long totalMs)
            throws IOException {
        List<Object> items = new ArrayList<>();
        for (Case c : results) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("class", c.className);
            row.put("method", c.method);
            row.put("passed", c.passed);
            row.put("millis", c.millis);
            if (c.error != null) row.put("error", c.error);
            items.add(row);
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("passed", passed);
        report.put("failed", failed);
        report.put("total", results.size());
        report.put("millis", totalMs);
        report.put("cases", items);
        Files.writeString(Path.of(path), Json.stringify(report) + "\n", StandardCharsets.UTF_8);
    }
}
