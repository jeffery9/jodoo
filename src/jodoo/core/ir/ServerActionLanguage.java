package jodoo.core.ir;

import jodoo.core.integration.Neutralization;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R38 language-neutral SPI for {@code ir.actions.server} code blocks.
 * Built-in languages are the legacy indentation-based {@code jodoo-script},
 * the indentation-free explicit-brace {@code jodoo-brace} syntax, and
 * compiled {@code java-handler} names. No Python interpreter, Java source
 * compilation or third-party scripting engine is introduced.
 */
public interface ServerActionLanguage {
    String[] LANGUAGE_IDS = {"jodoo-script", "jodoo-brace", "java-handler"};

    String id();

    String describe();

    /** Static validation using the same grammar as {@link #execute}. */
    void validate(String code);

    /** Executes one code block against the caller's Env and ACL invariant. */
    Object execute(Env env, String code, ServerActionContext ctx) throws Exception;

    Map<String, ServerActionLanguage> REGISTRY = new LinkedHashMap<>();

    static void register(ServerActionLanguage language) {
        if (language == null || language.id() == null || language.id().isBlank())
            throw new IllegalArgumentException("language id is required");
        synchronized (REGISTRY) { REGISTRY.put(language.id(), language); }
    }

    static ServerActionLanguage get(String id) {
        String key = id == null || id.isBlank() ? "jodoo-script" : id;
        synchronized (REGISTRY) { return REGISTRY.get(key); }
    }

    static List<Map<String, Object>> describeAll() {
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (REGISTRY) {
            List<String> ids = new ArrayList<>(REGISTRY.keySet());
            Collections.sort(ids);
            for (String id : ids) {
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("id", id);
                info.put("description", REGISTRY.get(id).describe());
                out.add(Map.copyOf(info));
            }
        }
        return List.copyOf(out);
    }

    /** Disabled on neutralized databases: no script or compiled handler executes. */
    static void assertEnabled(Env env) {
        Neutralization.assertEgressAllowed(env, "server.action.code");
    }

    /** Built-in language backed by the legacy indentation-based interpreter. */
    final class IndentedScript implements ServerActionLanguage {
        @Override public String id() { return "jodoo-script"; }
        @Override public String describe() { return "indentation-based Python-like code block"; }
        @Override public void validate(String code) { ServerActionCode.validate(code); }
        @Override public Object execute(Env env, String code, ServerActionContext ctx) throws Exception {
            assertEnabled(env);
            return ServerActionCode.execute(env, code, ctx);
        }
    }

    /** Built-in language backed by the indentation-free explicit-brace syntax. */
    final class BraceScript implements ServerActionLanguage {
        @Override public String id() { return "jodoo-brace"; }
        @Override public String describe() { return "indentation-free explicit-brace Python-like block"; }
        @Override public void validate(String code) { ServerActionBrace.validate(code); }
        @Override public Object execute(Env env, String code, ServerActionContext ctx) throws Exception {
            assertEnabled(env);
            return ServerActionBrace.execute(env, code, ctx);
        }
    }

    /** Built-in dispatcher for compiled Java handler names registered by addons. */
    final class CompiledHandler implements ServerActionLanguage {
        @Override public String id() { return "java-handler"; }
        @Override public String describe() { return "compiled Java ServerActionHandler registry"; }
        @Override public void validate(String code) {
            if (!ServerActionService.HANDLER_NAME.matcher(code == null ? "" : code).matches())
                throw new IllegalArgumentException("invalid compiled handler name: " + code);
        }
        @Override public Object execute(Env env, String code, ServerActionContext ctx) throws Exception {
            assertEnabled(env);
            validate(code);
            jodoo.core.meta.ServerActionHandler handler = env.reg.serverActions.get(code);
            if (handler == null) throw new IllegalArgumentException("unknown server action handler: " + code);
            return handler.execute(ctx);
        }
    }

    static void installDefaults() {
        register(new IndentedScript());
        register(new BraceScript());
        register(new CompiledHandler());
    }
}
