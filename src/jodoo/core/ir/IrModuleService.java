package jodoo.core.ir;

import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Record-level semantics for ir.module*: hierarchy and uniqueness constraints,
 * catalog projection from {@link Catalog}, derived dependency/exclusion states,
 * xml_id resolution and pending-state buttons.
 *
 * <p>Derived fields ({@code xml_id}, {@code depend_id}, {@code exclusion_id},
 * {@code state} on dependency/exclusion rows) are synchronized by this service,
 * consistent with the project's service-coordinated derived-field convention.</p>
 */
public final class IrModuleService {
    public record RpcOutcome(Object result, boolean handled) {}
    public static final RpcOutcome PASSTHROUGH = new RpcOutcome(null, false);

    /** Read-only module catalog view supplied by the module lifecycle layer. */
    public interface Catalog {
        List<Entry> entries();

        record Entry(String name, String version, String summary, String shortDesc,
                     String description, String author, String license, String category,
                     boolean application, boolean autoInstall, boolean installed,
                     boolean installable, int sequence, String icon,
                     List<String> depends, List<String> excludes) {}
    }

    private IrModuleService() {}

    /** Rejects a category whose parent chain loops back to itself. */
    public static void checkCategoryParent(Env env, int id) throws Exception {
        Set<Integer> seen = new LinkedHashSet<>();
        int cur = id;
        while (true) {
            if (!seen.add(cur)) break;
            Object parent = env.read(IrModuleDefs.IR_MODULE_CATEGORY, cur, "parent_id");
            if (parent == null) return;
            cur = ((Number) parent).intValue();
            if (cur == id)
                throw new IllegalArgumentException("circular category parent: " + id);
        }
    }

    /** Odoo ir.module.module _name_uniq. */
    public static void checkModuleNameUnique(Env env, int id) throws Exception {
        String name = str(env.read(IrModuleDefs.IR_MODULE_MODULE, id, "name"));
        for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                List.of(List.of("name", "=", name)), List.of()))
            if (((Number) row.get("id")).intValue() != id)
                throw new IllegalArgumentException("duplicate module name: " + name);
    }

    /** Enforces (module_id, name) uniqueness on dependency and exclusion rows. */
    public static void checkLinkUnique(Env env, String model, int id) throws Exception {
        Object moduleId = env.read(model, id, "module_id");
        String name = str(env.read(model, id, "name"));
        if (moduleId == null || name == null) return;
        for (Map<String, Object> row : env.searchRead(model, List.of(), List.of())) {
            if (((Number) row.get("id")).intValue() == id) continue;
            if (Objects.equals(row.get("module_id"), moduleId) && name.equals(row.get("name")))
                throw new IllegalArgumentException("duplicate " + model + " entry: " + name);
        }
    }

    /** Computes ir.module.category.xml_id from the first matching ir.model.data row. */
    public static int refreshXmlIds(Env env) throws Exception {
        List<Map<String, Object>> data = env.searchRead("ir.model.data",
                List.of(List.of("model", "=", IrModuleDefs.IR_MODULE_CATEGORY)), List.of());
        Map<Integer, String> byRow = new LinkedHashMap<>();
        for (Map<String, Object> d : data) {
            int resId = ((Number) d.get("res_id")).intValue();
            byRow.putIfAbsent(resId, str(d.get("module")) + "." + str(d.get("name")));
        }
        int updated = 0;
        for (Map<String, Object> cat : env.searchRead(IrModuleDefs.IR_MODULE_CATEGORY,
                List.of(), List.of())) {
            int id = ((Number) cat.get("id")).intValue();
            String want = byRow.getOrDefault(id, "");
            String current = str(cat.get("xml_id"));
            if (!want.equals(current == null ? "" : current)) {
                env.write(IrModuleDefs.IR_MODULE_CATEGORY, List.of(id),
                        Map.of("xml_id", want));
                updated++;
            }
        }
        return updated;
    }

    /** Projects a module catalog into ir.module.category / ir.module.module / link rows. */
    public static Map<String, Integer> sync(Env env, Catalog catalog) throws Exception {
        Map<String, Integer> categoryIds = syncCategories(env, catalog.entries());
        Map<String, Integer> moduleIds = new LinkedHashMap<>();
        for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                List.of(), List.of()))
            moduleIds.put(str(row.get("name")), ((Number) row.get("id")).intValue());

        for (Catalog.Entry e : catalog.entries()) {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("shortdesc", e.shortDesc() == null || e.shortDesc().isBlank()
                    ? e.name() : e.shortDesc());
            vals.put("summary", e.summary());
            vals.put("description", e.description());
            vals.put("author", e.author());
            vals.put("license", e.license() == null || e.license().isBlank()
                    ? "AGPL-3" : e.license());
            vals.put("application", e.application());
            vals.put("auto_install", e.autoInstall());
            vals.put("sequence", e.sequence());
            vals.put("icon", e.icon() == null || e.icon().isBlank()
                    ? MenuService.DEFAULT_ICON_PATH : e.icon());
            vals.put("installed_version", e.version());
            vals.put("latest_version", e.installed() ? e.version() : null);
            List<String> catPath = categoryPath(e.category());
            vals.put("category_id", catPath.isEmpty() ? null
                    : categoryIds.get(catPath.get(catPath.size() - 1)));
            Integer id = moduleIds.get(e.name());
            if (id == null) {
                vals.put("name", e.name());
                vals.put("state", !e.installable() ? "uninstallable"
                        : e.installed() ? "installed" : "uninstalled");
                id = env.create(IrModuleDefs.IR_MODULE_MODULE, vals);
                moduleIds.put(e.name(), id);
            } else {
                Map<String, Object> row = env.store.get(IrModuleDefs.IR_MODULE_MODULE, id);
                String current = str(row.get("state"));
                if (!pendingMatches(current, e.installed()))
                    vals.put("state", e.installed() ? "installed" : "uninstalled");
                writeIfChanged(env, IrModuleDefs.IR_MODULE_MODULE, id, vals);
            }
        }
        syncLinks(env, IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY, "depend_id",
                moduleIds, catalog.entries(), Catalog.Entry::depends);
        syncLinks(env, IrModuleDefs.IR_MODULE_MODULE_EXCLUSION, "exclusion_id",
                moduleIds, catalog.entries(), Catalog.Entry::excludes);
        refreshXmlIds(env);

        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("category", categoryIds.size());
        counts.put("module", moduleIds.size());
        counts.put("dependency", env.searchCount(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                jodoo.core.orm.Query.of()));
        counts.put("exclusion", env.searchCount(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                jodoo.core.orm.Query.of()));
        return counts;
    }

    private static Map<String, Integer> syncCategories(Env env, Collection<Catalog.Entry> entries)
            throws Exception {
        Map<String, Integer> byName = new LinkedHashMap<>();
        for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_CATEGORY,
                List.of(), List.of()))
            byName.put(str(row.get("name")), ((Number) row.get("id")).intValue());
        for (Catalog.Entry e : entries) {
            List<String> path = categoryPath(e.category());
            Integer parent = null;
            for (String name : path) {
                Integer id = byName.get(name);
                if (id == null) {
                    Map<String, Object> vals = new LinkedHashMap<>();
                    vals.put("name", name);
                    if (parent != null) vals.put("parent_id", parent);
                    id = env.create(IrModuleDefs.IR_MODULE_CATEGORY, vals);
                    byName.put(name, id);
                } else if (parent != null) {
                    Object old = env.read(IrModuleDefs.IR_MODULE_CATEGORY, id, "parent_id");
                    if (!Objects.equals(old, parent))
                        env.write(IrModuleDefs.IR_MODULE_CATEGORY, List.of(id),
                                Map.of("parent_id", parent));
                }
                parent = id;
            }
        }
        return byName;
    }

    private static void syncLinks(Env env, String model, String targetField,
                                  Map<String, Integer> moduleIds,
                                  Collection<Catalog.Entry> entries,
                                  java.util.function.Function<Catalog.Entry, List<String>> extractor)
            throws Exception {
        Map<String, Integer> rowKeys = new LinkedHashMap<>();
        List<Map<String, Object>> existing = env.searchRead(model, List.of(), List.of());
        for (Map<String, Object> row : existing)
            rowKeys.put(key(row.get("module_id"), row.get("name")),
                    ((Number) row.get("id")).intValue());
        Set<String> wanted = new LinkedHashSet<>();
        for (Catalog.Entry e : entries) {
            Integer moduleId = moduleIds.get(e.name());
            if (moduleId == null) continue;
            for (String dep : extractor.apply(e)) {
                if (dep == null || dep.isBlank()) continue;
                wanted.add(key(moduleId, dep));
                if (!rowKeys.containsKey(key(moduleId, dep))) {
                    int id = env.create(model, Map.of("name", dep, "module_id", moduleId));
                    rowKeys.put(key(moduleId, dep), id);
                }
            }
        }
        for (Map.Entry<String, Integer> e : new ArrayList<>(rowKeys.entrySet()))
            if (!wanted.contains(e.getKey())) {
                env.unlink(model, List.of(e.getValue()));
                rowKeys.remove(e.getKey());
            }
        for (int id : rowKeys.values()) refreshLink(env, model, targetField, id);
    }

    private static void refreshLink(Env env, String model, String targetField, int id)
            throws Exception {
        String name = str(env.read(model, id, "name"));
        Map<String, Object> stateRow = null;
        for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                List.of(List.of("name", "=", name)), List.of())) {
            stateRow = row;
            break;
        }
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put(targetField, stateRow == null ? null : stateRow.get("id"));
        vals.put("state", stateRow == null ? "unknown" : str(stateRow.get("state")));
        writeIfChanged(env, model, id, vals);
    }

    /** Odoo all_dependencies: transitive map of module name -> direct dependency names. */
    public static Map<String, List<String>> allDependencies(Env env, Collection<String> roots)
            throws Exception {
        Map<Integer, String> names = new LinkedHashMap<>();
        for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                List.of(), List.of()))
            names.put(((Number) row.get("id")).intValue(), str(row.get("name")));
        Map<String, List<String>> direct = new LinkedHashMap<>();
        for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                List.of(), List.of())) {
            String mod = names.get(intOrNull(row.get("module_id")));
            String dep = str(row.get("name"));
            if (mod != null && dep != null)
                direct.computeIfAbsent(mod, k -> new ArrayList<>()).add(dep);
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        List<String> frontier = new ArrayList<>(roots);
        while (!frontier.isEmpty()) {
            String cur = frontier.remove(0);
            if (out.containsKey(cur)) continue;
            List<String> deps = direct.getOrDefault(cur, List.of());
            out.put(cur, deps);
            frontier.addAll(deps);
        }
        return out;
    }

    /** Handles pending-state buttons and all_dependencies for ir.module.module. */
    public static RpcOutcome handleRpc(Env env, String model, String method, List<?> args)
            throws Exception {
        if (!IrModuleDefs.IR_MODULE_MODULE.equals(model)) return PASSTHROUGH;
        return switch (method) {
            case "button_install" -> pendingState(env, ids(args), "to install");
            case "button_uninstall" -> pendingState(env, ids(args), "to remove");
            case "button_upgrade" -> pendingState(env, ids(args), "to upgrade");
            case "all_dependencies" -> new RpcOutcome(allDependencies(env, strings(args)), true);
            default -> PASSTHROUGH;
        };
    }

    private static RpcOutcome pendingState(Env env, List<Integer> ids, String state) throws Exception {
        if (ids.isEmpty()) throw new IllegalArgumentException("module ids are required");
        env.write(IrModuleDefs.IR_MODULE_MODULE, ids, Map.of("state", state));
        return new RpcOutcome(true, true);
    }

    private static boolean pendingMatches(String current, boolean installed) {
        return "to install".equals(current) && !installed
                || "to remove".equals(current) && installed
                || "to upgrade".equals(current) && installed
                || "uninstallable".equals(current) && !installed;
    }

    private static void writeIfChanged(Env env, String model, int id, Map<String, Object> vals)
            throws Exception {
        Map<String, Object> row = env.store.get(model, id);
        if (row == null) return;
        Map<String, Object> changed = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : vals.entrySet())
            if (!Objects.equals(row.get(e.getKey()), e.getValue()))
                changed.put(e.getKey(), e.getValue());
        if (!changed.isEmpty()) env.write(model, List.of(id), changed);
    }

    private static List<String> categoryPath(String category) {
        if (category == null || category.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : category.split(" / "))
            if (!part.isBlank()) out.add(part.trim());
        return out;
    }

    private static String key(Object moduleId, Object name) {
        return moduleId + "::" + name;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Integer intOrNull(Object o) {
        return o instanceof Number n ? n.intValue() : null;
    }

    private static List<Integer> ids(List<?> args) {
        if (args.isEmpty()) return List.of();
        List<Integer> out = new ArrayList<>();
        for (Object x : args.get(0) instanceof List<?> l ? l : List.of(args.get(0)))
            out.add(((Number) x).intValue());
        return out;
    }

    private static List<String> strings(List<?> args) {
        if (args.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : args.get(0) instanceof List<?> l ? l : List.of(args.get(0)))
            out.add(String.valueOf(x));
        return out;
    }
}
