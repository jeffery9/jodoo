package jodoo.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Composed, immutable model: metadata fields + ordered method layers. */
public final class Model {
    public final String name;
    public final Map<String, FieldDef> fields = new LinkedHashMap<>();
    public final List<String> mods = new ArrayList<>();
    final Map<String, List<Layer>> methods = new LinkedHashMap<>();
    final List<Constraint> constraints = new ArrayList<>();
    final Map<String, String> delegates = new LinkedHashMap<>();
    final Map<String, String[]> proxyFields = new LinkedHashMap<>();

    Model(String name) { this.name = name; }

    public List<String> fieldOrder() { return List.copyOf(fields.keySet()); }
    public List<String> methodChain(String method) {
        List<Layer> layers = methods.get(method);
        if (layers == null) return List.of();
        List<String> out = new ArrayList<>();
        for (Layer l : layers) out.add(l.module);
        return out;
    }
    public List<Constraint> constraints() { return List.copyOf(constraints); }
    public List<String> methodNames() { return List.copyOf(methods.keySet()); }
    public boolean isProxyField(String field) { return proxyFields.containsKey(field); }

    static final class Layer {
        final String module;
        final Method fn;
        Layer(String module, Method fn) { this.module = module; this.fn = fn; }
    }
}
