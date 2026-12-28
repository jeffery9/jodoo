package jodoo.addons.model_api_crud_demo.models;

import jodoo.core.module.AddonCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class CrudCode implements AddonCode {
    @Override public String addon() { return "model_api_crud_demo"; }

    @Override
    public List<MethodSpec> methods() {
        return List.of(
                new MethodSpec("demo.order", "create", (call, args) -> {
                    Map<String, Object> vals = call.vals();
                    Object name = vals.get("name");
                    vals.put("name", (name == null ? "" : String.valueOf(name)) + "!");
                    return call.invokeSuper(vals);
                }),
                new MethodSpec("demo.order", "search", (call, args) -> {
                    List<Object> domain = new ArrayList<>();
                    if (args.length > 0 && args[0] instanceof List<?> list)
                        domain.addAll(list);
                    if (!domain.isEmpty()) domain.add(0, "&");
                    domain.add(List.of("name", "not ilike", "%hidden%"));
                    Object[] next = args.clone();
                    next[0] = domain;
                    return call.invokeSuper(next);
                }));
    }
}
