package jodoo.core.module;

import jodoo.core.meta.Method;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Unit guards for addon Java business-logic declarations. */
public class AddonCodeTest {
    @Test("MethodSpec rejects invalid model names, invalid method names and null bodies")
    public void methodSpecGuards() {
        Method noop = (call, args) -> true;
        for (String model : List.of("", "Todo.Task", "todo..task", "9todo")) {
            try { new AddonCode.MethodSpec(model, "action_ok", noop); throw new AssertionError(model); }
            catch (IllegalArgumentException expected) { isTrue(expected.getMessage().contains("model")); }
        }
        for (String name : List.of("", "Action", "9action", "action-ok")) {
            try { new AddonCode.MethodSpec("todo.task", name, noop); throw new AssertionError(name); }
            catch (IllegalArgumentException expected) { isTrue(expected.getMessage().contains("name")); }
        }
        try { new AddonCode.MethodSpec("todo.task", "action_ok", null); throw new AssertionError("null"); }
        catch (IllegalArgumentException expected) { isTrue(expected.getMessage().contains("body")); }
        AddonCode.MethodSpec ok = new AddonCode.MethodSpec("todo.task", "action_ok", noop);
        eq(ok.model(), "todo.task");
        eq(ok.name(), "action_ok");
    }

    @Test("Code controller declarations require a handler and valid route, auth, type and methods")
    public void codeControllerGuards() {
        AddonController.Handler handler = (env, req) -> req.path().get("id");
        try { AddonController.code("todo", "/todo/x", List.of("GET"), "none", "json", null, null);
            throw new AssertionError("null handler"); }
        catch (IllegalArgumentException expected) { isTrue(expected.getMessage().contains("handler")); }
        for (String auth : List.of("root", "admin")) {
            try { AddonController.code("todo", "/todo/x", List.of("GET"), auth, "json", null, handler);
                throw new AssertionError(auth); }
            catch (IllegalArgumentException expected) { isTrue(expected.getMessage().contains("auth")); }
        }
        for (String type : List.of("xml", "html")) {
            try { AddonController.code("todo", "/todo/x", List.of("GET"), "none", type, null, handler);
                throw new AssertionError(type); }
            catch (IllegalArgumentException expected) { isTrue(expected.getMessage().contains("type")); }
        }
        for (String route : List.of("relative", "/todo/../x")) {
            try { AddonController.code("todo", route, List.of("GET"), "none", "json", null, handler);
                throw new AssertionError(route); }
            catch (IllegalArgumentException expected) { isTrue(expected.getMessage().contains("route")); }
        }
        AddonController ok = AddonController.code("todo", "/todo/code/<int:id>",
                List.of("POST"), "user", "json", null, handler);
        notNull(ok.handler);
        eq(ok.match("/todo/code/7").get("id"), 7);
        isTrue(ok.allows("POST"));
        isFalse(ok.allows("GET"));
        AddonController.Request req = new AddonController.Request("todo", "/todo/code/7", "POST",
                Map.of("id", 7), Map.of("days", "3"), Map.of("days", 4), 2);
        eq(req.uid(), 2);
        eq(req.path().get("id"), 7);
    }
}
