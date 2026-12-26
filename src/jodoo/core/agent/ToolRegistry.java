package jodoo.core.agent;

import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ServerActionService;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.meta.Registry;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic, ACL-enforced tool surface generated from the Registry.
 * Every tool executes on the caller's Env: no sudo, no dynamic code, no Store bypass.
 */
public final class ToolRegistry {
    public record Tool(String name, String description, Map<String, Object> parameters,
                       Executor executor, Set<String> allowedArgs, boolean pure) {
        public interface Executor { Object execute(Env env, Map<String, Object> args) throws Exception; }
        public Tool(String name, String description, Map<String, Object> parameters,
                    Executor executor, Set<String> allowedArgs) {
            this(name, description, parameters, executor, allowedArgs, false);
        }
    }

    private static final Set<String> PURE_TOOLS = Set.of(
            "search_read", "read", "get_action", "get_view", "metadata",
            "get_rule_snapshot", "explain_record", "simulate_change");
    public static final Set<String> REASONING_TOOLS = Set.of(
            "get_rule_snapshot", "explain_record", "simulate_change");

    private final Map<String, Tool> tools = new LinkedHashMap<>();

    public ToolRegistry(Registry reg) {
        this(reg, null);
    }

    /** R47 role-scoped tool registry: only names in the declared allowlist are exposed. */
    public ToolRegistry(Registry reg, Set<String> allowedNames) {
        if (reg == null) throw new IllegalArgumentException("registry is required");
        register(new Tool("search_read", "Search and read records of a model",
                schema("model", "string", "domain", "array", "fields", "array", "limit", "integer"),
                (env, a) -> {
                    Query q = Query.of();
                    if (a.containsKey("domain") && a.get("domain") instanceof List<?> d)
                        q = q.domain(new ArrayList<>(d));
                    if (a.containsKey("limit")) q = q.limit(((Number) a.get("limit")).intValue());
                    List<String> fields = a.containsKey("fields") ? strings(a.get("fields")) : List.of();
                    return env.searchRead(str(a.get("model")), q, fields);
                }, args("model", "domain", "fields", "limit")));
        register(new Tool("read", "Read fields of specific record ids",
                schema("model", "string", "ids", "array", "fields", "array"),
                (env, a) -> env.read(str(a.get("model")), ints(a.get("ids")),
                        a.containsKey("fields") ? strings(a.get("fields")) : List.of()),
                args("model", "ids", "fields")));
        register(new Tool("create", "Create one record",
                schema("model", "string", "vals", "object"),
                (env, a) -> env.create(str(a.get("model")), asMap(a.get("vals"))),
                args("model", "vals")));
        register(new Tool("write", "Update specific record ids",
                schema("model", "string", "ids", "array", "vals", "object"),
                (env, a) -> {
                    env.write(str(a.get("model")), ints(a.get("ids")), asMap(a.get("vals")));
                    return true;
                }, args("model", "ids", "vals")));
        register(new Tool("unlink", "Delete specific record ids",
                schema("model", "string", "ids", "array"),
                (env, a) -> {
                    env.unlink(str(a.get("model")), ints(a.get("ids")));
                    return true;
                }, args("model", "ids")));
        register(new Tool("get_action", "Resolve an action xmlid",
                schema("xmlid", "string"),
                (env, a) -> {
                    XmlIds.Ref ref = XmlIds.ref(env, str(a.get("xmlid")));
                    Map<String, Object> out = new LinkedHashMap<>(ref.toMap());
                    if (IrDefs.IR_ACTIONS_ACT_WINDOW.equals(ref.model())) {
                        List<Integer> ids = env.search(IrDefs.IR_ACTIONS_ACT_WINDOW,
                                Query.of().domain(List.of(List.of("id", "=", ref.resId()))));
                        if (!ids.isEmpty())
                            out.putAll(env.read(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(ids.get(0)),
                                    List.of("name", "res_model", "view_mode")).get(0));
                    }
                    return out;
                }, args("xmlid")));
        register(new Tool("get_view", "Read the first view arch for a model and type",
                schema("model", "string", "type", "string"),
                (env, a) -> {
                    List<Object> domain = new ArrayList<>();
                    domain.add(List.of("model", "=", str(a.get("model"))));
                    if (a.containsKey("type")) domain.add(List.of("type", "=", str(a.get("type"))));
                    List<Integer> ids = env.search(IrDefs.IR_UI_VIEW, Query.of().domain(domain));
                    if (ids.isEmpty()) return null;
                    return env.read(IrDefs.IR_UI_VIEW, List.of(ids.get(0)),
                            List.of("name", "type", "arch")).get(0);
                }, args("model", "type")));
        register(new Tool("execute_server_action", "Execute an ir.actions.server row by xmlid or id",
                schema("xmlid", "string", "action_id", "integer",
                        "active_model", "string", "active_ids", "array"),
                (env, a) -> {
                    Map<String, Object> ctx = new LinkedHashMap<>();
                    if (a.containsKey("active_model")) ctx.put("active_model", a.get("active_model"));
                    if (a.containsKey("active_ids")) ctx.put("active_ids", a.get("active_ids"));
                    if (a.containsKey("xmlid"))
                        return ServerActionService.execute(env, str(a.get("xmlid")), ctx);
                    return ServerActionService.execute(env,
                            ((Number) a.get("action_id")).intValue(), ctx);
                }, args("xmlid", "action_id", "active_model", "active_ids")));
        register(new Tool("metadata", "Inspect field metadata for a model",
                schema("model", "string"),
                (env, a) -> {
                    String model = str(a.get("model"));
                    jodoo.core.meta.Model def = env.reg.model(model);
                    if (def == null || def.abstractModel)
                        throw new IllegalArgumentException("unknown concrete model: " + model);
                    return ModelIntrospector.fieldsGet(env.reg, model);
                },
                args("model")));
        register(new Tool("get_rule_snapshot", "Read a generation-pinned, ACL-filtered rule snapshot",
                schema("model", "string", "generation", "integer"),
                (env, a) -> a.containsKey("generation")
                        ? RuleSnapshotService.snapshot(env, str(a.get("model")),
                                ((Number) a.get("generation")).longValue())
                        : RuleSnapshotService.snapshot(env, str(a.get("model"))),
                args("model", "generation"), true));
        register(new Tool("explain_record", "Explain a record's process position with evidence pointers",
                schema("model", "string", "record_id", "integer"),
                (env, a) -> RuleSnapshotService.explain(env, str(a.get("model")),
                        ((Number) a.get("record_id")).intValue()),
                args("model", "record_id"), true));
        register(new Tool("simulate_change", "Dry-run a change in a rollback-only sandbox Env",
                schema("model", "string", "operation", "string", "record_id", "integer",
                        "vals", "object"),
                (env, a) -> RuleSnapshotService.simulateChange(env, str(a.get("model")),
                        str(a.get("operation")), a.get("record_id") instanceof Number n
                                ? n.intValue() : null,
                        a.get("vals") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of()),
                args("model", "operation", "record_id", "vals"), true));
        for (AiToolSpec spec : reg.ai.tools()) {
            if (tools.containsKey(spec.name()))
                throw new IllegalArgumentException(
                        "AI tool conflicts with a built-in tool: " + spec.name());
            register(new Tool(spec.name(), spec.description(), spec.parameters(),
                    spec.handler()::execute, spec.allowedArgs(), spec.pure()));
        }
        if (allowedNames != null) tools.keySet().retainAll(allowedNames);
    }

    /** Only pure, read-only and rollback-only tools allowed in a reasoning sandbox. */
    public ToolRegistry sandboxTools() {
        Map<String, Tool> pure = new LinkedHashMap<>();
        for (Tool t : tools.values()) if (isPure(t.name())) pure.put(t.name(), t);
        return new ToolRegistry(pure);
    }

    private ToolRegistry(Map<String, Tool> source) { tools.putAll(source); }

    /** True for pure reasoning / read-only tools and explicitly pure addon tools. */
    public boolean isPure(String name) {
        Tool t = tools.get(name);
        return t != null && (t.pure() || isPureTool(name));
    }

    /** True for built-in pure tools, independent of a generated Registry. */
    public static boolean isPureTool(String name) {
        return name != null && PURE_TOOLS.contains(name);
    }

    public List<ModelProvider.ToolSpec> specs() {
        List<ModelProvider.ToolSpec> out = new ArrayList<>();
        for (Tool t : tools.values())
            out.add(new ModelProvider.ToolSpec(t.name(), t.description(), t.parameters()));
        return List.copyOf(out);
    }

    public Set<String> names() { return Set.copyOf(tools.keySet()); }

    /** Validates the tool name and argument allowlist, then executes on the caller's Env. */
    public Object execute(Env env, String name, String argumentsJson) throws Exception {
        if (name == null || !tools.containsKey(name))
            throw new IllegalArgumentException("unknown tool: " + name);
        Tool tool = tools.get(name);
        Map<String, Object> raw = argumentsJson == null || argumentsJson.isBlank()
                ? Map.of() : Json.object(argumentsJson);
        if (!tool.allowedArgs().containsAll(raw.keySet()))
            throw new IllegalArgumentException("unsupported argument for " + name + ": " + raw.keySet());
        return tool.executor().execute(env, raw);
    }

    private void register(Tool tool) { tools.put(tool.name(), tool); }

    private static Set<String> args(String... names) { return Set.of(names); }

    private static Map<String, Object> schema(String... pairs) {
        Map<String, Object> props = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            props.put(pairs[i], Map.of("type", pairs[i + 1]));
        return Map.of("type", "object", "properties", props);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }

    private static List<Integer> ints(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<Integer> out = new ArrayList<>();
        for (Object x : l) out.add(((Number) x).intValue());
        return out;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
