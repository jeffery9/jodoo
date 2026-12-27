package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentRoleService;
import jodoo.core.agent.AgentSkillService;
import jodoo.core.bdd.BddSupport;
import jodoo.core.config.ServerConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AgentDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.MenuService;
import jodoo.core.meta.AiAgentSpec;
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
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/ai_agent_management.feature. */
public class AiAgentManagementBddTest {
    private static RegistryManager managerWithIr() {
        return RegistryPresets.withResModels(List.of());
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

    private static Env seedBase(RegistryManager manager, Store memory) throws Exception {
        Env env = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        BddSupport.resUser(env, "admin", "Admin", company, List.of(group));
        return env;
    }

    private static ServerConfig enabledConfig() {
        return ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
    }

    private static Map<String, Object> skillVals(String name, String provider, String tools) {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("description", "Managed " + name);
        vals.put("instructions", "Use partner_count to review managed partners.");
        vals.put("allowed_tools", tools);
        vals.put("provider_name", provider);
        vals.put("active", true);
        return vals;
    }

    private static Map<String, Object> definitionVals(String name, String tools) {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("description", "Managed agent " + name);
        vals.put("message_kind", "task");
        vals.put("domain", "sales");
        vals.put("model", "res.partner");
        vals.put("xmlid", "");
        vals.put("allowed_tools", tools);
        vals.put("provider_name", "scripted");
        vals.put("handoff_policy", "human");
        vals.put("active", true);
        return vals;
    }

    private static int createViaLayer(Env env, String model, Map<String, Object> vals)
            throws Exception {
        return ((Number) env.invoke(model, List.of(), "create", vals)).intValue();
    }

    @Test("Given the ai addon package is installed with web; when I load the agent definition and skill views, actions, menus and save records through the webclient; then list, form and search views expose every definition and skill field, window actions and nested AI menus resolve for both management screens, and valid records are created and updated while duplicate or invalid records are rejected")
    public void managementViewsActionsMenusAndCrud() throws Exception {
        RegistryManager manager = managerWithIr();
        Store memory = new MemoryStore();
        ModuleManager modules = installAi(manager, memory);
        Env installed = seedBase(manager, memory);
        WebApp app = new WebApp(manager, memory, modules, new AclService());

        for (String xmlid : List.of(
                "ai.view_ai_agent_list", "ai.view_ai_agent_form",
                "ai.view_ai_agent_search",
                "ai.view_ai_agent_skill_list", "ai.view_ai_agent_skill_form",
                "ai.view_ai_agent_skill_search"))
            notNull(XmlIds.find(installed, xmlid), "missing AI management view xmlid: " + xmlid);

        Map<String, List<String>> formFields = Map.of(
                AiDefs.AGENT, List.of("name", "description", "message_kind",
                        "domain", "model", "xmlid", "allowed_tools", "provider_name",
                        "handoff_policy", "active"),
                AiDefs.AGENT_SKILL, List.of("name", "description", "instructions",
                        "allowed_tools", "provider_name", "active"));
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

        Map<String, String> actions = new LinkedHashMap<>();
        actions.put("action_ai_agent", AiDefs.AGENT);
        actions.put("action_ai_agent_skill", AiDefs.AGENT_SKILL);
        Map<String, Integer> actionIds = new LinkedHashMap<>();
        for (Map.Entry<String, String> action : actions.entrySet()) {
            WebApp.Response loaded = app.handle("GET", "/web/action/load",
                    "xmlid=ai." + action.getKey());
            eq(action.getKey() + " load status", loaded.status(), 200);
            Map<String, Object> descriptor = Json.object(loaded.body());
            eq(descriptor.get("type"), "ir.actions.act_window");
            eq(descriptor.get("res_model"), action.getValue());
            eq(descriptor.get("executable"), true);
            actionIds.put(action.getKey(), ((Number) descriptor.get("id")).intValue());
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(installed).get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menus.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        eq(byXmlid.get("ai.menu_ai_agents").get("action_model"),
                "ir.actions.act_window");
        eq(byXmlid.get("ai.menu_ai_agents").get("action_id"),
                actionIds.get("action_ai_agent"));
        eq(byXmlid.get("ai.menu_ai_skills").get("action_model"), "ir.actions.act_window");
        eq(byXmlid.get("ai.menu_ai_skills").get("action_id"),
                actionIds.get("action_ai_agent_skill"));

        WebApp.Response created = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"" + AiDefs.AGENT_SKILL + "\",\"method\":\"create\","
                        + "\"args\":[{\"name\":\"web_managed_skill\","
                        + "\"description\":\"Managed from webclient\","
                        + "\"instructions\":\"Use partner_count to count partners.\","
                        + "\"allowed_tools\":\"partner_count, search_read\","
                        + "\"provider_name\":\"scripted\"}],\"kwargs\":{}}");
        eq("webclient skill create status", created.status(), 200);
        int skillId = ((Number) Json.object(created.body()).get("result")).intValue();
        WebApp.Response written = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"" + AiDefs.AGENT_SKILL + "\",\"method\":\"write\","
                        + "\"args\":[[" + skillId + "],{\"description\":\"Updated from webclient\"}],"
                        + "\"kwargs\":{}}");
        eq("webclient skill write status", written.status(), 200);
        eq(installed.read(AiDefs.AGENT_SKILL, skillId, "description"), "Updated from webclient");

        WebApp.Response duplicate = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"" + AiDefs.AGENT_SKILL + "\",\"method\":\"create\","
                        + "\"args\":[{\"name\":\"web_managed_skill\","
                        + "\"description\":\"Duplicate\",\"instructions\":\"Duplicate\","
                        + "\"allowed_tools\":\"partner_count\"}],\"kwargs\":{}}");
        eq("duplicate skill create status", duplicate.status(), 400);
        isTrue(String.valueOf(duplicate.body()).contains("duplicate AI skill"),
                duplicate.body());

        WebApp.Response invalid = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"" + AiDefs.AGENT + "\",\"method\":\"create\","
                        + "\"args\":[{\"name\":\"bad_agent\",\"description\":\"Bad\","
                        + "\"message_kind\":\"task\",\"allowed_tools\":\"\","
                        + "\"handoff_policy\":\"human\"}],\"kwargs\":{}}");
        eq("invalid definition create status", invalid.status(), 400);
        eq(installed.search(AiDefs.AGENT, List.of()), List.of());
    }

    @Test("Given the ai addon installed with persisted agent definitions and skills; when the runtime resolves and runs the active managed agent and skill; then the managed skill is listed without instructions and describes and runs with its audit prompt, the managed agent role resolves and provisions its dedicated agent user, and inactive records are hidden from the runtime and duplicates are rejected before any stored write")
    public void managedRecordsValidateAndDriveRuntime() throws Exception {
        RegistryManager manager = managerWithIr();
        Store memory = new MemoryStore();
        installAi(manager, memory);
        Env env = seedBase(manager, memory);
        env.create("res.partner", Map.of("name", "Acme"));
        env.create("res.partner", Map.of("name", "Other"));

        int skillId = createViaLayer(env, AiDefs.AGENT_SKILL,
                skillVals("managed_review", "scripted", "partner_count, search_read"));
        isTrue(skillId > 0, "managed skill record must be created");
        eq(AgentSkillService.list(env).size(), 3);
        Map<String, Object> managedDescriptor = AgentSkillService.list(env).stream()
                .filter((row) -> "managed_review".equals(row.get("name")))
                .findFirst().orElseThrow();
        eq(managedDescriptor.get("allowed_tools"), List.of("partner_count", "search_read"));
        eq(managedDescriptor.get("provider"), "scripted");
        isFalse(managedDescriptor.containsKey("instructions"), "list omits instructions");
        isTrue(String.valueOf(AgentSkillService.describe(env, "managed_review")
                        .get("instructions")).contains("Use partner_count"),
                "describe includes stored instructions");

        AgentLoop.Result result = AgentSkillService.start(env, "managed_review",
                "Review managed partners", enabledConfig());
        eq(result.status(), "done");
        eq(result.output(), "addon provider done");
        eq(result.iterations(), 2);
        eq(result.steps().size(), 1);
        eq(result.steps().get(0).get("tool"), "partner_count");
        eq(env.read(AgentDefs.RUN, result.runId(), "skill"), "managed_review");
        List<Integer> sessions = env.search(AgentDefs.SESSION,
                List.of(List.of("run_id", "=", result.runId())));
        eq(sessions.size(), 1);
        eq(env.read(AgentDefs.SESSION, sessions.get(0), "skill"), "managed_review");
        isTrue(String.valueOf(env.read(AgentDefs.SESSION, sessions.get(0), "system_prompt"))
                        .contains("Use partner_count to review managed partners."),
                "managed skill instructions must be composed into the session prompt");

        Throwable duplicate = throwsOf(IllegalArgumentException.class,
                () -> createViaLayer(env, AiDefs.AGENT_SKILL,
                        skillVals("managed_review", null, "partner_count")));
        isTrue(String.valueOf(duplicate.getMessage()).contains("duplicate AI skill"),
                duplicate.getMessage());
        Throwable staticDuplicate = throwsOf(IllegalArgumentException.class,
                () -> createViaLayer(env, AiDefs.AGENT_SKILL,
                        skillVals("partner_review", null, "partner_count")));
        isTrue(String.valueOf(staticDuplicate.getMessage()).contains("already declared"),
                staticDuplicate.getMessage());
        throwsOf(IllegalArgumentException.class,
                () -> createViaLayer(env, AiDefs.AGENT_SKILL,
                        skillVals("bad_skill", null, "")));
        eq(env.search(AiDefs.AGENT_SKILL, List.of()).size(), 1);

        int otherSkill = createViaLayer(env, AiDefs.AGENT_SKILL,
                skillVals("managed_other", null, "partner_count"));
        Throwable renameDuplicate = throwsOf(IllegalArgumentException.class,
                () -> env.invoke(AiDefs.AGENT_SKILL, List.of(otherSkill), "write",
                        List.of(otherSkill), Map.of("name", "managed_review")));
        isTrue(String.valueOf(renameDuplicate.getMessage()).contains("duplicate AI skill"),
                renameDuplicate.getMessage());
        env.invoke(AiDefs.AGENT_SKILL, List.of(skillId), "write",
                List.of(skillId), Map.of("instructions", "Updated managed instructions."));
        eq(env.read(AiDefs.AGENT_SKILL, skillId, "instructions"),
                "Updated managed instructions.");
        env.invoke(AiDefs.AGENT_SKILL, List.of(skillId), "write",
                List.of(skillId), Map.of("active", false));
        eq(AgentSkillService.list(env).size(), 3);
        throwsOf(IllegalArgumentException.class,
                () -> AgentSkillService.require(env, "managed_review"));
        env.invoke(AiDefs.AGENT_SKILL, List.of(skillId), "write",
                List.of(skillId), Map.of("active", true));
        eq(AgentSkillService.list(env).size(), 4);

        int definitionId = createViaLayer(env, AiDefs.AGENT,
                definitionVals("managed_agent", "partner_count, search_read"));
        AiAgentSpec role = AgentRoleService.role(env, "managed_agent");
        notNull(role, "managed agent role must resolve");
        eq(role.allowedTools(), List.of("partner_count", "search_read"));
        eq(role.handoffPolicy(), "human");
        eq(AgentRoleService.roles(env).size(), 1);
        int agentUid = AgentRoleService.provision(env, role);
        isTrue(agentUid > 0, "managed agent user must be provisioned");
        eq(env.read("res.users", agentUid, "login"), "agent.managed_agent");
        eq(AgentRoleService.provision(env, role), agentUid);

        Throwable agentDuplicate = throwsOf(IllegalArgumentException.class,
                () -> createViaLayer(env, AiDefs.AGENT,
                        definitionVals("managed_agent", "partner_count")));
        isTrue(String.valueOf(agentDuplicate.getMessage()).contains("duplicate AI agent"),
                agentDuplicate.getMessage());
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke(AiDefs.AGENT, List.of(definitionId), "write",
                        List.of(definitionId), Map.of("handoff_policy", "invalid")));
        eq(env.search(AiDefs.AGENT, List.of()).size(), 1);

        env.invoke(AiDefs.AGENT, List.of(definitionId), "write",
                List.of(definitionId), Map.of("active", false));
        isNull("inactive definition must not resolve", AgentRoleService.role(env, "managed_agent"));
        eq(AgentRoleService.roles(env).size(), 0);
        AgentRoleService.withdrawUninstalled(env);
        eq(env.search("res.users",
                List.of(List.of("login", "=", "agent.managed_agent"))).size(), 0);
    }

    @Test("Given the ai addon installed with active managed definitions, skills and a provisioned agent user; when the ai addon is uninstalled and stale agent principals are withdrawn; then the addon-owned definition and skill models and their UI data are withdrawn, the runtime returns to the generation-contributed skills and roles without stored definitions, and the stale agent user principal is removed")
    public void uninstallWithdrawsManagedDefinitionsAndSkills() throws Exception {
        RegistryManager manager = managerWithIr();
        Store memory = new MemoryStore();
        ModuleManager modules = installAi(manager, memory);
        Env env = seedBase(manager, memory);
        createViaLayer(env, AiDefs.AGENT_SKILL,
                skillVals("uninstall_skill", "scripted", "partner_count"));
        createViaLayer(env, AiDefs.AGENT,
                definitionVals("uninstall_agent", "partner_count"));
        AiAgentSpec role = AgentRoleService.role(env, "uninstall_agent");
        notNull(role, "managed agent role must resolve before uninstall");
        int agentUid = AgentRoleService.provision(env, role);
        eq(env.read("res.users", agentUid, "login"), "agent.uninstall_agent");
        eq(AgentSkillService.list(env).size(), 3);

        modules.uninstall("ai");
        Env after = new Env(manager.current(), memory);
        isNull("definition model withdrawn", manager.current().model(AiDefs.AGENT));
        isNull("skill model withdrawn", manager.current().model(AiDefs.AGENT_SKILL));
        isNull("definition views withdrawn",
                XmlIds.find(after, "ai.view_ai_agent_form"));
        isNull("skill views withdrawn", XmlIds.find(after, "ai.view_ai_agent_skill_form"));
        isNull("definition action withdrawn", XmlIds.find(after, "ai.action_ai_agent"));
        isNull("skill action withdrawn", XmlIds.find(after, "ai.action_ai_agent_skill"));
        isNull("definition menu withdrawn", XmlIds.find(after, "ai.menu_ai_agents"));
        isNull("skill menu withdrawn", XmlIds.find(after, "ai.menu_ai_skills"));
        eq(AgentSkillService.list(after).size(), 0);
        eq(AgentRoleService.roles(after).size(), 0);
        AgentRoleService.withdrawUninstalled(after);
        eq(after.search("res.users",
                List.of(List.of("login", "=", "agent.uninstall_agent"))).size(), 0);
    }
}
