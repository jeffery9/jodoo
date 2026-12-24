package jodoo.core.module;

import jodoo.core.runtime.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Unit-level verification of addon controller declarations and declarative methods. */
public class AddonExtensionsTest {

    @Test("Controller declarations validate routes, auth, type and HTTP methods")
    public void controllerValidation() {
        AddonController c = new AddonController("todo", "/todo/item/{id}/done",
                List.of("post"), "user", "json", "todo.task", "action_done",
                List.of("$path.id"), List.of(), null, null);
        eq(c.methods(), java.util.Set.of("POST"));
        eq(c.match("/todo/item/7/done").get("id"), "7");
        isNull(c.match("/todo/item/7/other"));
        isTrue(c.allows("post"));
        isTrue(!c.allows("GET"));
        for (Map<?, ?> bad : List.of(
                Map.of("route", "relative/path", "result", "x"),
                Map.of("route", "/x/../y", "result", "x"),
                Map.of("route", "/x", "auth", "root", "result", "x"),
                Map.of("route", "/x", "type", "xml", "result", "x"),
                Map.of("route", "/x", "method", "action"),
                Map.of("route", "/x"))) {
            try {
                AddonController.fromMap("todo", (Map<String, Object>) bad);
                isTrue(false, "expected controller rejection: " + bad);
            } catch (IllegalArgumentException expected) {
                isTrue(true);
            }
        }
        try {
            new AddonController("../etc", "/x", null, null, null, null, null, null, null, "ok", null);
            isTrue(false, "expected addon name rejection");
        } catch (IllegalArgumentException expected) {
            isTrue(true);
        }
    }

    @Test("Declarative method declarations validate access, steps and parameters")
    public void methodValidation() {
        AddonMethod m = AddonMethod.fromMap(Map.of(
                "name", "action_custom",
                "access", "write",
                "params", List.of("priority"),
                "steps", List.of(Map.of("op", "write", "values", Map.of("priority", "$priority")))));
        eq(m.name(), "action_custom");
        eq(m.access(), "write");
        eq(m.params(), List.of("priority"));
        eq(m.steps().size(), 1);
        for (Map<?, ?> bad : List.of(
                Map.of("name", "", "steps", List.of(Map.of("op", "return"))),
                Map.of("name", "a", "access", "sudo", "steps", List.of(Map.of("op", "return"))),
                Map.of("name", "a", "steps", List.of()),
                Map.of("name", "a", "steps", List.of(Map.of("op", "unknown"))))) {
            try {
                AddonMethod.fromMap((Map<String, Object>) bad);
                isTrue(false, "expected method rejection: " + bad);
            } catch (IllegalArgumentException expected) {
                isTrue(true);
            }
        }
        try {
            new AddonMethod("a", List.of(), null, List.of(Map.of("op", "return")));
            isTrue(true);
        } catch (IllegalArgumentException expected) {
            isTrue(false, "valid method rejected");
        }
    }

    @Test("Declarative addon methods participate in the ordered method layer chain with super")
    public void methodLayerChainAndSuper() throws Exception {
        ModelDef base = ModelDef.define("demo")
                .field(jodoo.core.meta.FieldDef.of("name", jodoo.core.meta.FieldType.CHAR).build())
                .method("action", (call, args) -> "base:" + call.get("name"))
                .build();
        AddonMethod extension = AddonMethod.fromMap(Map.of(
                "name", "action",
                "steps", List.of(
                        Map.of("op", "call", "method", "action", "super", true, "bind", "parent"),
                        Map.of("op", "return", "value", Map.of("parent", "$parent", "own", true)))));
        ModelDef ext = ModelDef.define("demo_ext", "").inherit("demo")
                .method("action", extension).build();
        Registry reg = Registry.compose(1, List.of(base, ext));
        Env env = new Env(reg, new MemoryStore());
        int id = env.create("demo", Map.of("name", "alpha"));
        Object result = env.invoke("demo", List.of(id), "action");
        isTrue(result instanceof Map<?, ?> m
                && "base:alpha".equals(m.get("parent"))
                && Boolean.TRUE.equals(m.get("own")), String.valueOf(result));
    }
}
