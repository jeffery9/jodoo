package jodoo.core.module;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Dependency resolution for business modules: topological order with Odoo's
 * sequence/name tie-break, cycle and missing-dependency detection, and
 * reverse-dependency lookup for uninstall protection.
 */
public final class ModuleGraph {
    private ModuleGraph() {}

    /** Returns targets plus transitive dependencies; dependencies first, then sequence/name order. */
    public static List<String> order(Map<String, ModuleManifest> catalog,
                                     Collection<String> targets) {
        Set<String> closure = new LinkedHashSet<>();
        for (String target : targets) visit(target, catalog, new LinkedHashSet<>(), new HashSet<>(), closure);

        Map<String, Integer> indegree = new LinkedHashMap<>();
        Map<String, List<String>> dependents = new LinkedHashMap<>();
        for (String name : closure) {
            List<String> deps = catalog.get(name).depends;
            int degree = 0;
            for (String dep : deps) {
                if (!closure.contains(dep)) continue;
                degree++;
                dependents.computeIfAbsent(dep, k -> new ArrayList<>()).add(name);
            }
            indegree.put(name, degree);
        }
        PriorityQueue<String> ready = new PriorityQueue<>((a, b) -> {
            int c = Integer.compare(catalog.get(a).sequence, catalog.get(b).sequence);
            return c != 0 ? c : a.compareTo(b);
        });
        for (String name : closure) if (indegree.get(name) == 0) ready.add(name);
        List<String> out = new ArrayList<>();
        while (!ready.isEmpty()) {
            String name = ready.poll();
            out.add(name);
            for (String child : dependents.getOrDefault(name, List.of()))
                if (indegree.compute(child, (k, d) -> d - 1) == 0) ready.add(child);
        }
        return out;
    }

    /** Returns already-installed modules that directly depend on {@code name}. */
    public static List<String> installedDependents(Map<String, ModuleManifest> catalog,
                                                   Set<String> installed, String name) {
        List<String> out = new ArrayList<>();
        for (String installedName : installed) {
            ModuleManifest m = catalog.get(installedName);
            if (m != null && m.depends.contains(name)) out.add(installedName);
        }
        return out;
    }

    private static void visit(String name, Map<String, ModuleManifest> catalog,
                              Set<String> visiting, Set<String> visited, Set<String> closure) {
        if (visiting.contains(name))
            throw new IllegalStateException("cyclic module dependency: " + name);
        if (visited.contains(name)) return;
        ModuleManifest m = catalog.get(name);
        if (m == null) throw new IllegalArgumentException("unknown module: " + name);
        visiting.add(name);
        for (String dep : m.depends) {
            if (!catalog.containsKey(dep))
                throw new IllegalArgumentException("missing dependency " + dep + " required by " + name);
            visit(dep, catalog, visiting, visited, closure);
        }
        visiting.remove(name);
        visited.add(name);
        closure.add(name);
    }
}
