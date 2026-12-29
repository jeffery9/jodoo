package jodoo.addons.ai;

import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentSkillService;
import jodoo.core.config.ServerConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_skills.feature. */
public class AgentSkillBddTest {
    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;

        Runtime() throws Exception {
            List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
            mgr = RegistryPresets.withResModels(defs);
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
        }
    }

    private static ModuleManager installAi(Runtime r) throws Exception {
        ModuleManager modules = new ModuleManager(r.mgr, r.store);
        modules.register(AddonPackage.manifest("base"));
        modules.register(AddonPackage.manifest("web"));
        modules.register(AddonPackage.manifest("ai"));
        modules.install("ai");
        return modules;
    }

    private static ServerConfig enabledConfig() {
        return ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
    }

    private static int sessionFor(Runtime r, int runId) {
        List<Integer> ids = r.root.search(AgentDefs.SESSION,
                List.of(List.of("run_id", "=", runId)));
        isFalse(ids.isEmpty(), "a durable session exists for run " + runId);
        return ids.get(0);
    }

    @Test("Given the ai addon package is registered; when ModuleManager installs it and then uninstalls it; then the generation carries partner_count, the scripted provider and the partner skills only while installed and the previous generation remains immutable after uninstall")
    public void addonContributionsFollowInstallLifecycle() throws Exception {
        Runtime r = new Runtime();
        ModuleManager modules = new ModuleManager(r.mgr, r.store);
        modules.register(AddonPackage.manifest("base"));
        modules.register(AddonPackage.manifest("web"));
        modules.register(AddonPackage.manifest("ai"));
        isTrue(r.mgr.current().ai.tools().isEmpty(), "no tool before install");
        isTrue(r.mgr.current().ai.skills().isEmpty(), "no skill before install");
        List<String> installedOrder = modules.install("ai");
        isTrue(installedOrder.contains("ai"), "install must include ai");
        isTrue(installedOrder.contains("web"), "install must include the web dependency");
        Registry installed = r.mgr.current();
        eq(installed.ai.tools().size(), 13);
        eq(installed.ai.tools().get(0).name(), "partner_count");
        eq(installed.ai.tools().get(1).name(), "handoff_page_create");
        eq(installed.ai.tools().get(5).name(), "handoff_page_deliver");
        eq(installed.ai.tools().get(6).name(), "handoff_page_replace");
        eq(installed.ai.tools().get(7).name(), "handoff_identity_verification_start");
        eq(installed.ai.tools().get(11).name(), "handoff_identity_verification_abort");
        eq(installed.ai.tools().get(12).name(), "handoff_page_delivery_status");
        eq(installed.ai.providers().size(), 1);
        eq(installed.ai.providers().get(0).name(), "scripted");
        eq(installed.ai.skills().size(), 2);
        eq(installed.ai.skills().get(0).name(), "partner_review");
        eq(installed.ai.skill("partner_review").providerName(), "scripted");
        eq(installed.ai.skill("partner_review").allowedTools(),
                List.of("partner_count", "search_read"));
        eq(installed.ai.skills().get(1).name(), "partner_summary");
        isNull(installed.ai.skill("partner_summary").providerName());

        modules.uninstall("ai");
        isTrue(r.mgr.current().ai.tools().isEmpty(), "tool withdrawn on uninstall");
        isTrue(r.mgr.current().ai.providers().isEmpty(), "provider withdrawn on uninstall");
        isTrue(r.mgr.current().ai.skills().isEmpty(), "skills withdrawn on uninstall");
        eq(installed.ai.tools().size(), 13);
        eq(installed.ai.providers().size(), 1);
        eq(installed.ai.skills().size(), 2);
    }

    @Test("Given the ai addon installed with partner records and an AI-enabled configuration; when the partner_review and partner_summary skills are started; then the scripted provider calls partner_count on the caller Env and returns its final answer and the session and run store each skill name and composed system prompt")
    public void addonSkillsRunThroughContributedProvider() throws Exception {
        Runtime r = new Runtime();
        installAi(r);
        Env env = new Env(r.mgr.current(), r.store);
        env.create("res.partner", Map.of("name", "Acme"));
        env.create("res.partner", Map.of("name", "Other"));
        ServerConfig cfg = enabledConfig();

        AgentLoop.Result review = AgentSkillService.start(env, "partner_review",
                "Review partner access", cfg);
        eq(review.status(), "done");
        eq(review.output(), "addon provider done");
        eq(review.iterations(), 2);
        size(review.steps(), 1);
        eq(review.steps().get(0).get("tool"), "partner_count");
        eq(String.valueOf(review.steps().get(0).get("result")), "2");
        eq(env.read(AgentDefs.RUN, review.runId(), "skill"), "partner_review");
        Map<String, Object> reviewSession = r.store.get(AgentDefs.SESSION,
                sessionFor(r, review.runId()));
        eq(reviewSession.get("skill"), "partner_review");
        isTrue(String.valueOf(reviewSession.get("system_prompt")).contains("partner_review"),
                String.valueOf(reviewSession.get("system_prompt")));
        isTrue(String.valueOf(reviewSession.get("system_prompt")).contains("Use partner_count"),
                String.valueOf(reviewSession.get("system_prompt")));

        AgentLoop.Result summary = AgentSkillService.start(env, "partner_summary",
                "Summarize partners", cfg);
        eq(summary.status(), "done");
        eq(summary.output(), "addon provider done");
        size(summary.steps(), 1);
        eq(summary.steps().get(0).get("tool"), "partner_count");
        eq(env.read(AgentDefs.RUN, summary.runId(), "skill"), "partner_summary");
        Map<String, Object> summarySession = r.store.get(AgentDefs.SESSION,
                sessionFor(r, summary.runId()));
        eq(summarySession.get("skill"), "partner_summary");
        isTrue(String.valueOf(summarySession.get("system_prompt")).contains("Summarize"),
                String.valueOf(summarySession.get("system_prompt")));

        List<Map<String, Object>> listed = AgentSkillService.list(env);
        eq(listed.size(), 2);
        eq(listed.get(0).get("name"), "partner_review");
        eq(listed.get(1).get("name"), "partner_summary");
        isFalse(listed.get(0).containsKey("instructions"), "list omits instructions");
        isTrue(AgentSkillService.describe(env, "partner_summary").containsKey("instructions"),
                AgentSkillService.describe(env, "partner_summary").toString());
    }

    @Test("Given the ai addon installed and an unknown skill name or a disabled runtime; when a skill start is requested; then the request is rejected before any provider call or audit row and the registered skills remain unchanged")
    public void addonSkillValidationRejectsFailClosed() throws Exception {
        Runtime r = new Runtime();
        installAi(r);
        Env env = new Env(r.mgr.current(), r.store);
        long generation = r.mgr.current().generation;
        int skills = r.mgr.current().ai.skills().size();
        throwsOf(IllegalArgumentException.class,
                () -> AgentSkillService.start(env, "missing_skill", "Review", enabledConfig()));
        throwsOf(IllegalArgumentException.class,
                () -> AgentSkillService.start(env, "partner_review", "Review",
                        ServerConfig.defaults()));
        eq(r.mgr.current().generation, generation);
        eq(r.mgr.current().ai.skills().size(), skills);
        eq(r.store.ids(AgentDefs.RUN).size(), 0);
        eq(r.store.ids(AgentDefs.SESSION).size(), 0);
    }
}
