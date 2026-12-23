package jodoo.core;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal Odoo-style JSON-RPC + online model administration over pure JDK HTTP. */
public final class RpcServer {
    private final RegistryManager manager;
    private final Store store;
    private HttpServer server;

    public RpcServer(RegistryManager manager, Store store) {
        this.manager = manager;
        this.store = store;
    }

    public int start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/jsonrpc", this::handleRpc);
        server.createContext("/admin", this::handleAdmin);
        server.createContext("/health", this::handleHealth);
        server.start();
        return server.getAddress().getPort();
    }

    public void stop() { if (server != null) server.stop(0); }

    private void handleHealth(HttpExchange ex) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generation", manager.generation());
        out.put("models", manager.current().models.size());
        respond(ex, 200, Json.stringify(out));
    }

    private void handleRpc(HttpExchange ex) throws IOException {
        try {
            Map<String, Object> req = Json.object(body(ex));
            Map<String, Object> params = asMap(req.get("params"));
            String model = str(params.get("model"));
            String method = str(params.get("method"));
            List<?> args = params.get("args") instanceof List<?> l ? l : List.of();
            Env env = Env.bootstrap(manager.current(), store);
            Object result = dispatch(env, model, method, args);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("jsonrpc", "2.0");
            out.put("result", result);
            out.put("generation", env.reg.generation);
            respond(ex, 200, Json.stringify(out));
        } catch (Exception e) {
            respond(ex, 400, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    private Object dispatch(Env env, String model, String method, List<?> args) throws Exception {
        return switch (method) {
            case "search_read" -> env.searchRead(model, asList(args, 0),
                    args.size() > 1 ? strings(args.get(1)) : List.of());
            case "search" -> env.search(model, asList(args, 0));
            case "read" -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (int id : ints(args.get(0))) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", id);
                    for (String f : args.size() > 1 ? strings(args.get(1)) : env.reg.model(model).fieldOrder())
                        if (!f.equals("id")) row.put(f, env.read(model, id, f));
                    rows.add(row);
                }
                yield rows;
            }
            case "create" -> env.create(model, asMap(args.get(0)));
            case "write" -> {
                env.write(model, ints(args.get(0)), asMap(args.get(1)));
                yield true;
            }
            case "unlink" -> {
                env.unlink(model, ints(args.get(0)));
                yield true;
            }
            case "fields_get" -> {
                Model m = env.reg.model(model);
                Map<String, Object> out = new LinkedHashMap<>();
                for (FieldDef f : m.fields.values()) {
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("type", f.type.name().toLowerCase(java.util.Locale.ROOT));
                    meta.put("string", f.label);
                    meta.put("required", f.required);
                    meta.put("readonly", f.readonly);
                    meta.put("compute", f.compute != null);
                    meta.put("proxy", m.isProxyField(f.name));
                    out.put(f.name, meta);
                }
                yield out;
            }
            default -> env.invoke(model, ints(args.get(0)), method,
                    args.size() > 1 ? args.subList(1, args.size()).toArray() : new Object[0]);
        };
    }

    private void handleAdmin(HttpExchange ex) throws IOException {
        try {
            Map<String, Object> req = Json.object(body(ex));
            String action = str(req.get("action"));
            if ("get_models".equals(action)) {
                respond(ex, 200, Json.stringify(introspectModels()));
                return;
            }
            if ("get_fields".equals(action)) {
                String name = str(req.get("model"));
                Model m = manager.current().model(name);
                if (m == null) throw new IllegalArgumentException("unknown model " + name);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("generation", manager.generation());
                out.put("model", name);
                out.put("abstract", m.abstractModel);
                out.put("mixins", m.mixins());
                out.put("fields", fieldMeta(m));
                respond(ex, 200, Json.stringify(out));
                return;
            }
            Registry reg = switch (action) {
                case "add_model" -> {
                    ModelDef.Builder b = ModelDef.define("dyn", str(req.get("model")));
                    if (Boolean.TRUE.equals(req.get("abstract")) || Boolean.TRUE.equals(req.get("mixin")))
                        b.abstractModel(true);
                    if (req.containsKey("inherit"))
                        b.inherit(strings(req.get("inherit")).toArray(String[]::new));
                    for (Map.Entry<String, Object> ie : asMap(req.get("inherits")).entrySet())
                        b.inherits(ie.getKey(), str(ie.getValue()));
                    for (FieldDef f : fieldSpecs(req)) b.field(f);
                    yield manager.addModel(b.build());
                }
                case "add_mixin" -> manager.addMixin(str(req.get("model")), fieldSpecs(req));
                case "apply_mixin" -> manager.applyMixin(str(req.get("model")),
                        strings(req.get("mixins")).toArray(String[]::new));
                case "add_field" -> manager.addField(str(req.get("model")),
                        fieldFromMap(asMap(req.get("field"))));
                case "add_fields" -> manager.addFields(str(req.get("model")), fieldSpecs(req));
                case "set_compute" -> manager.setCompute(str(req.get("model")), str(req.get("field")),
                        str(req.get("expr")), strings(req.get("depends")).toArray(String[]::new));
                case "add_constraint" -> manager.addConstraint(str(req.get("model")),
                        strings(req.get("fields")), str(req.get("method")));
                case "add_inherits" -> manager.addInherits(str(req.get("model")),
                        str(req.get("delegate")), str(req.get("link")));
                default -> throw new IllegalArgumentException("unknown admin action: " + action);
            };
            respond(ex, 200, Json.stringify(Map.of("generation", reg.generation, "models", reg.models.size())));
        } catch (Exception e) {
            respond(ex, 400, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    private Map<String, Object> introspectModels() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generation", manager.generation());
        Map<String, Object> models = new LinkedHashMap<>();
        for (Model m : manager.current().models.values()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("modules", m.mods);
            entry.put("abstract", m.abstractModel);
            entry.put("inherit", m.inheritChain());
            entry.put("mixins", m.mixins());
            entry.put("inherits", m.delegates());
            entry.put("fields", fieldMeta(m));
            entry.put("methods", m.methodNames());
            models.put(m.name, entry);
        }
        out.put("models", models);
        return out;
    }

    private Map<String, Object> fieldMeta(Model m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (FieldDef f : m.fields.values()) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("type", f.type.name().toLowerCase(java.util.Locale.ROOT));
            meta.put("string", f.label);
            meta.put("required", f.required);
            meta.put("readonly", f.readonly);
            meta.put("compute", f.compute != null);
            meta.put("store", f.store);
            meta.put("proxy", m.isProxyField(f.name));
            if (m.proxyOf(f.name) != null)
                meta.put("related", m.proxyOf(f.name)[1] + "." + m.proxyOf(f.name)[2]);
            if (f.defaultValue != null) meta.put("default", f.defaultValue);
            if (f.comodel != null) meta.put("comodel", f.comodel);
            if (f.inverse != null) meta.put("inverse", f.inverse);
            if (!f.selection.isEmpty()) meta.put("selection", f.selection);
            out.put(f.name, meta);
        }
        return out;
    }

    private List<FieldDef> fieldSpecs(Map<String, Object> req) {
        List<FieldDef> out = new ArrayList<>();
        for (Object o : asList(req, "fields")) out.add(fieldFromMap(asMap(o)));
        return out;
    }

    private FieldDef fieldFromMap(Map<String, Object> f) {
        FieldType t = FieldType.parse(str(f.get("type")));
        FieldDef.Builder b = FieldDef.of(str(f.get("name")), t);
        if (f.containsKey("label")) b.label(str(f.get("label")));
        if (f.containsKey("required")) b.required(Boolean.TRUE.equals(f.get("required")));
        if (f.containsKey("readonly")) b.readonly(Boolean.TRUE.equals(f.get("readonly")));
        if (f.containsKey("store")) b.store(Boolean.TRUE.equals(f.get("store")));
        if (f.containsKey("comodel")) b.comodel(str(f.get("comodel")));
        if (f.containsKey("inverse")) b.inverse(str(f.get("inverse")));
        if (f.containsKey("default")) b.defaultValue(f.get("default"));
        if (f.containsKey("selection")) b.selection(strings(f.get("selection")).toArray(String[]::new));
        if (f.containsKey("compute")) b.compute(str(f.get("compute")),
                strings(f.get("depends")).toArray(String[]::new));
        return b.build();
    }

    private static void respond(HttpExchange ex, int code, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    private static String body(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }
    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static List<?> asList(Map<String, Object> m, String key) {
        return m.get(key) instanceof List<?> l ? l : List.of();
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
    @SuppressWarnings("unchecked")
    private static List<Object> asList(List<?> args, int i) {
        return args.size() > i && args.get(i) instanceof List<?> l ? (List<Object>) l : List.of();
    }
}
