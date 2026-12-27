package jodoo.addons.ai;

import jodoo.core.config.ServerConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AgentDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.bdd.BddSupport;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/ai_console.feature. */
public class AiConsoleBddTest {
    private static RegistryManager managerWithIr() {
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        return manager;
    }

    private static ModuleManager installAi(RegistryManager manager, Store memory) throws Exception {
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("ai");
        return modules;
    }

    @Test("Given the ai addon package is installed with its data files, web and AI contributions; when I load the AI views, window and client actions, menus and declared addon assets; then the agent session kanban view selects the session board renderer and list, form and search views cover every AI model, the AI management console and chatbox client actions and nested AI menus resolve, declared CSS and JavaScript assets are served while tests and traversal paths return 404, and the AI management views list and open persisted session and run records")
    public void viewsMenusAssetsAndConsoleViews() throws Exception {
        RegistryManager manager = managerWithIr();
        Store memory = new MemoryStore();
        ModuleManager modules = installAi(manager, memory);
        Env installed = new Env(manager.current(), memory);
        eq(manager.current().ai.skills().size(), 2);
        int currency = BddSupport.resCurrency(installed, "USD", "$");
        int company = BddSupport.resCompany(installed, "Alpha", currency);
        int group = BddSupport.resGroup(installed, "Internal User", null);
        BddSupport.resUser(installed, "admin", "Admin", company, List.of(group));
        WebApp app = new WebApp(manager, memory, modules, new AclService());

        for (String xmlid : List.of(
                "ai.view_ai_agent_session_list", "ai.view_ai_agent_session_form",
                "ai.view_ai_agent_session_search", "ai.view_ai_agent_session_kanban",
                "ai.view_ai_agent_run_list", "ai.view_ai_agent_run_form",
                "ai.view_ai_agent_run_search",
                "ai.view_ai_agent_message_list", "ai.view_ai_agent_message_form",
                "ai.view_ai_agent_message_search",
                "ai.view_ai_agent_objective_list", "ai.view_ai_agent_objective_form",
                "ai.view_ai_agent_objective_search",
                "ai.view_ai_agent_dead_letter_list", "ai.view_ai_agent_dead_letter_form",
                "ai.view_ai_agent_dead_letter_search",
                "ai.view_ai_agent_reasoning_list", "ai.view_ai_agent_reasoning_form",
                "ai.view_ai_agent_reasoning_search"))
            notNull(XmlIds.find(installed, xmlid), "missing AI view xmlid: " + xmlid);

        WebApp.Response sessionViews = app.handle("GET", "/web/dataset/load_views",
                "model=ai.agent.session&views=list,kanban,form,search");
        eq("session load_views status", sessionViews.status(), 200);
        Map<?, ?> sessionDescriptors = (Map<?, ?>) Json.object(sessionViews.body()).get("views");
        for (String type : List.of("list", "kanban", "form", "search")) {
            Map<?, ?> descriptor = (Map<?, ?>) sessionDescriptors.get(type);
            notNull(descriptor, "missing primary session view " + type);
            isFalse(String.valueOf(descriptor.get("arch")).isBlank(), "blank arch for " + type);
        }
        String kanbanArch = String.valueOf(((Map<?, ?>) sessionDescriptors.get("kanban")).get("arch"));
        isTrue(kanbanArch.contains("js_class=\"ai_session_board\"")
                        && kanbanArch.contains("default_group_by=\"state\""),
                "session kanban must select the session board and group by state");
        String sessionForm = String.valueOf(((Map<?, ?>) sessionDescriptors.get("form")).get("arch"));
        for (String field : List.of("prompt", "state", "skill", "system_prompt", "output",
                "run_id"))
            isTrue(sessionForm.contains("name=\"" + field + "\""),
                    "session form must expose field " + field);

        Map<String, List<String>> formFields = Map.of(
                AgentDefs.RUN, List.of("prompt", "state", "skill", "session_id", "output"),
                AgentDefs.MESSAGE, List.of("session_id", "run_id", "role", "content", "sequence"),
                AgentDefs.OBJECTIVE, List.of("name", "agent", "active", "handoff_policy"),
                AgentDefs.DEAD_LETTER, List.of("envelope_id", "channel", "reason", "body"),
                AgentDefs.REASONING, List.of("tool", "conclusion", "unknown", "session_id"));
        for (Map.Entry<String, List<String>> entry : formFields.entrySet()) {
            WebApp.Response loaded = app.handle("GET", "/web/dataset/load_views",
                    "model=" + entry.getKey() + "&views=list,form,search");
            eq(entry.getKey() + " load_views status", loaded.status(), 200);
            Map<?, ?> descriptors = (Map<?, ?>) Json.object(loaded.body()).get("views");
            for (String type : List.of("list", "form", "search")) {
                Map<?, ?> descriptor = (Map<?, ?>) descriptors.get(type);
                notNull(descriptor, entry.getKey() + " missing primary view " + type);
                isFalse(String.valueOf(descriptor.get("arch")).isBlank(),
                        entry.getKey() + " blank arch for " + type);
            }
            String formArch = String.valueOf(((Map<?, ?>) descriptors.get("form")).get("arch"));
            for (String field : entry.getValue())
                isTrue(formArch.contains("name=\"" + field + "\""),
                        entry.getKey() + " form must expose field " + field);
        }

        WebApp.Response consoleLoader = app.handle("GET", "/web/action/load",
                "xmlid=ai.action_ai_console");
        eq(consoleLoader.status(), 200);
        Map<String, Object> console = Json.object(consoleLoader.body());
        eq(console.get("type"), "ir.actions.client");
        eq(console.get("tag"), "ai.console");
        eq(console.get("res_model"), AgentDefs.SESSION);
        eq(console.get("xmlid"), "ai.action_ai_console");
        eq(console.get("executable"), true);

        WebApp.Response chatboxLoader = app.handle("GET", "/web/action/load",
                "xmlid=ai.action_ai_chatbox");
        eq(chatboxLoader.status(), 200);
        Map<String, Object> chatbox = Json.object(chatboxLoader.body());
        eq(chatbox.get("type"), "ir.actions.client");
        eq(chatbox.get("tag"), "ai.chatbox");
        eq(chatbox.get("res_model"), AgentDefs.SESSION);
        eq(chatbox.get("executable"), true);

        Map<String, String> windowActions = new LinkedHashMap<>();
        windowActions.put("action_ai_session", AgentDefs.SESSION);
        windowActions.put("action_ai_run", AgentDefs.RUN);
        windowActions.put("action_ai_message", AgentDefs.MESSAGE);
        windowActions.put("action_ai_objective", AgentDefs.OBJECTIVE);
        windowActions.put("action_ai_dead_letter", AgentDefs.DEAD_LETTER);
        windowActions.put("action_ai_reasoning", AgentDefs.REASONING);
        for (Map.Entry<String, String> action : windowActions.entrySet()) {
            WebApp.Response loaded = app.handle("GET", "/web/action/load",
                    "xmlid=ai." + action.getKey());
            eq(action.getKey(), loaded.status(), 200);
            Map<String, Object> descriptor = Json.object(loaded.body());
            eq(descriptor.get("type"), "ir.actions.act_window");
            eq(descriptor.get("res_model"), action.getValue());
            eq(descriptor.get("executable"), true);
            isTrue(!String.valueOf(descriptor.get("view_mode")).isBlank(), action.getKey());
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(installed).get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menus.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        for (String xmlid : List.of("ai.menu_ai", "ai.menu_ai_console", "ai.menu_ai_chatbox",
                "ai.menu_ai_sessions", "ai.menu_ai_runs", "ai.menu_ai_messages",
                "ai.menu_ai_objectives", "ai.menu_ai_dead_letters",
                "ai.menu_ai_reasoning"))
            isTrue(byXmlid.containsKey(xmlid), "missing AI menu xmlid: " + xmlid);
        eq(byXmlid.get("ai.menu_ai").get("web_icon"), "lucide:sparkles");
        eq(byXmlid.get("ai.menu_ai_console").get("action_model"), "ir.actions.client");
        eq(byXmlid.get("ai.menu_ai_console").get("action_id"),
                ((Number) console.get("id")).intValue());
        eq(byXmlid.get("ai.menu_ai_chatbox").get("action_model"), "ir.actions.client");
        eq(byXmlid.get("ai.menu_ai_chatbox").get("action_id"),
                ((Number) chatbox.get("id")).intValue());
        eq(byXmlid.get("ai.menu_ai_sessions").get("action_model"), "ir.actions.act_window");
        eq(byXmlid.get("ai.menu_ai_runs").get("action_model"), "ir.actions.act_window");

        WebApp.Response bootstrap = app.handle("GET", "/web/bootstrap", "uid=1");
        eq(bootstrap.status(), 200);
        List<?> assets = (List<?>) Json.object(bootstrap.body()).get("assets");
        for (String path : List.of(
                "/web/addons/ai/static/src/css/ai_console.css",
                "/web/addons/ai/static/src/js/ai_console.js"))
            isTrue(assets.stream().anyMatch((a) -> path.equals(((Map<?, ?>) a).get("path"))),
                    "bootstrap must advertise " + path);
        WebApp.Response js = app.handle("GET",
                "/web/addons/ai/static/src/js/ai_console.js", null);
        eq(js.status(), 200);
        isTrue(js.contentType().startsWith("application/javascript"));
        eq(js.body(), AddonPackage.text("ai", "static/src/js/ai_console.js"));
        isTrue(js.body().contains("ai_session_board")
                && js.body().contains("ai.console")
                && js.body().contains("ai.chatbox"));
        WebApp.Response css = app.handle("GET",
                "/web/addons/ai/static/src/css/ai_console.css", null);
        eq(css.status(), 200);
        isTrue(css.contentType().startsWith("text/css"));
        isTrue(css.body().contains(".o_ai_console") && css.body().contains(".o_ai_chatbox"));
        eq(app.handle("POST", "/web/addons/ai/static/src/js/ai_console.js", null).status(), 405);
        eq(app.handle("GET", "/web/addons/ai/tests/js/ai_console.test.js", null).status(), 404);
        eq(app.handle("GET", "/web/addons/ai/static/../manifest.toml", null).status(), 404);

        int sessionId = installed.create(AgentDefs.SESSION, Map.of(
                "prompt", "Inspect <script>alert(1)</script>",
                "state", "done", "skill", "partner_review"));
        installed.create(AgentDefs.RUN, Map.of(
                "prompt", "Inspect partners", "state", "done",
                "skill", "partner_review", "session_id", sessionId, "iterations", 2));
        WebApp.Response listedSessions = app.handle("GET", "/web/dataset/search_read",
                "model=ai.agent.session&fields=prompt,state,skill&uid=1");
        eq(listedSessions.status(), 200);
        Map<String, Object> sessionPayload = Json.object(listedSessions.body());
        eq(((Number) sessionPayload.get("total")).intValue(), 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sessionRows =
                (List<Map<String, Object>>) sessionPayload.get("records");
        eq(sessionRows.size(), 1);
        eq(sessionRows.get(0).get("id"), sessionId);
        eq(sessionRows.get(0).get("state"), "done");
        eq(sessionRows.get(0).get("skill"), "partner_review");

        WebApp.Response listedRuns = app.handle("GET", "/web/dataset/search_read",
                "model=ai.agent.run&fields=prompt,state,skill,iterations,session_id&uid=1");
        eq(listedRuns.status(), 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> runRows =
                (List<Map<String, Object>>) Json.object(listedRuns.body()).get("records");
        eq(runRows.size(), 1);
        eq(runRows.get(0).get("state"), "done");
        eq(runRows.get(0).get("skill"), "partner_review");
        eq(((Number) runRows.get(0).get("iterations")).intValue(), 2);
    }

    @Test("Given the ai addon installed with web and an AI-enabled server configuration; when a chatbox client lists skills and runs the partner_review skill through JSON-RPC; then the listed skills carry names, descriptions and tool allowlists without instructions, the skill run returns the scripted provider answer and audits the skill and system prompt on the session and run, and uninstalling the ai addon withdraws its skills and UI data")
    public void chatboxRpcSkillRunAuditsSession() throws Exception {
        RegistryManager manager = managerWithIr();
        Store memory = new MemoryStore();
        ModuleManager modules = installAi(manager, memory);
        Env installed = new Env(manager.current(), memory);
        installed.create("res.partner", Map.of("name", "Acme"));
        installed.create("res.partner", Map.of("name", "Other"));
        eq(manager.current().ai.skills().size(), 2);
        ServerConfig cfg = ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
        RpcServer rpc = new RpcServer(manager, memory, modules, true).withAi(cfg);

        RpcServer.Reply listed = rpc.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                        + "\"model\":\"ai.agent\",\"method\":\"ai_agent_skill_list\",\"args\":[]}}");
        eq(listed.status(), 200);
        isTrue(listed.json().contains("partner_review"), listed.json());
        isTrue(listed.json().contains("partner_summary"), listed.json());
        isTrue(listed.json().contains("allowed_tools"), listed.json());
        isFalse(listed.json().contains("Use partner_count to count accessible partner records"),
                listed.json());

        RpcServer.Reply ran = rpc.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                        + "\"model\":\"ai.agent\",\"method\":\"ai_agent_skill_run\","
                        + "\"args\":[\"partner_review\",\"Review partners from chatbox\"]}}");
        eq(ran.status(), 200);
        Map<String, Object> body = Json.object(ran.json());
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) body.get("result");
        eq(result.get("state"), "done");
        eq(result.get("output"), "addon provider done");
        eq(((Number) result.get("iterations")).intValue(), 2);
        int runId = ((Number) result.get("run_id")).intValue();
        List<Integer> sessions = installed.search(AgentDefs.SESSION,
                List.of(List.of("run_id", "=", runId)));
        eq(sessions.size(), 1);
        eq(installed.read(AgentDefs.SESSION, sessions.get(0), "skill"), "partner_review");
        isTrue(String.valueOf(installed.read(AgentDefs.SESSION, sessions.get(0), "system_prompt"))
                .contains("partner_review"));
        eq(installed.read(AgentDefs.RUN, runId, "skill"), "partner_review");
        List<Integer> messages = installed.search(AgentDefs.MESSAGE,
                List.of(List.of("run_id", "=", runId)));
        isFalse(messages.isEmpty(), "chatbox run must persist transcript messages");

        modules.uninstall("ai");
        Env after = new Env(manager.current(), memory);
        isTrue(manager.current().ai.skills().isEmpty(), "skills withdrawn on uninstall");
        isNull("AI views withdrawn on uninstall",
                XmlIds.find(after, "ai.view_ai_agent_session_form"));
        isNull("AI menus withdrawn on uninstall", XmlIds.find(after, "ai.menu_ai"));
        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(after).get("menus");
        isFalse(menus.values().stream().anyMatch((node) -> node instanceof Map<?, ?> m
                && "ai.menu_ai".equals(String.valueOf(m.get("xmlid")))),
                "AI menu no longer resolves after uninstall");
    }
}
