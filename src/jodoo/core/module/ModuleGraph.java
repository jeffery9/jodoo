package jodoo.core.module;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Dependency resolution for business modules: topological order and cycle detection. */
public final class ModuleGraph {
    private ModuleGraph() {}

    /** Returns targets plus all transitive dependencies, dependencies first. */
    public static List<String> order(Map<String, ModuleManifest> catalog,
                                     Collection<String> targets) {
        List<String> out = new ArrayList<>();
        Set<String> visiting = new LinkedHashSet<>();
        Set<String> visited = new LinkedHashSet<>();
        for (String target : targets) visit(target, catalog, visiting, visited, out);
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
                              Set<String> visiting, Set<String> visited, List<String> out) {
        if (visiting.contains(name))
            throw new IllegalStateException("cyclic module dependency: " + name);
        if (visited.contains(name)) return;
        ModuleManifest m = catalog.get(name);
        if (m == null) throw new IllegalArgumentException("unknown module: " + name);
        visiting.add(name);
        for (String dep : m.depends) {
            if (!catalog.containsKey(dep))
                throw new IllegalArgumentException("missing dependency " + dep + " required by " + name);
            visit(dep, catalog, visiting, visited, out);
        }
        visiting.remove(name);
        visited.add(name);
        out.add(name);
    }
}
