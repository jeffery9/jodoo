package jodoo.addons.ai;

import com.sun.net.httpserver.HttpServer;
import jodoo.addons.ai.models.AiDefs;
import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentProviderService;
import jodoo.core.agent.AgentService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.agent.OpenAiModelProvider;
import jodoo.core.bdd.BddSupport;
import jodoo.core.config.ServerConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AgentDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.meta.AiProviderConfig;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.security.MaskingService;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/ai_provider_management.feature. */
public class AiProviderManagementBddTest {
    private static final String KEY_ID = "ai.provider.secret";
    private static final String SECRET = "provider-test-key-material";
    private static final String TOKEN = "secret-provider-token";

    @Before
    public void setup() {
        jodoo.core.integration.Neutralization.setConfigOverride(null);
        MaskingService.setKey(KEY_ID, SECRET);
    }

    @After
    public void teardown() {
        jodoo.core.integration.Neutralization.setConfigOverride(null);
        MaskingService.removeKey(KEY_ID);
    }

    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final ModuleManager modules;
        final Env env;

        Runtime() throws Exception {
            mgr = RegistryPresets.withResModels(List.of());
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            modules = new ModuleManager(mgr, store);
            new ModuleMetaAdmin(mgr, store, modules);
            WebBackend.installAuto(modules);
            AddonPackage.registerAll(modules);
            modules.install("ai");
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            env = seedBase(mgr, store);
        }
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

    private static Map<String, Object> providerVals(String name, String url, String model,
                                                     String token, Object timeout) {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("description", "Managed provider " + name);
        vals.put("url", url);
        if (model != null) vals.put("model", model);
        if (token != null) vals.put("access_token", token);
        if (timeout != null) vals.put("timeout_millis", timeout);
        vals.put("active", true);
        return vals;
    }

    private static WebApp.Response createViaWeb(WebApp app, Map<String, Object> vals) {
        return app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"" + AiDefs.PROVIDER + "\",\"method\":\"create\","
                        + "\"args\":[" + Json.stringify(vals) + "],\"kwargs\":{}}");
    }

    private static WebApp.Response writeViaWeb(WebApp app, int id, Map<String, Object> vals) {
        return app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"" + AiDefs.PROVIDER + "\",\"method\":\"write\","
                        + "\"args\":[[" + id + "]," + Json.stringify(vals) + "],"
                        + "\"kwargs\":{}}");
    }

    private static int createViaLayer(Env env, Map<String, Object> vals) throws Exception {
        return ((Number) env.invoke(AiDefs.PROVIDER, List.of(), "create", vals)).intValue();
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id")))
            return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static Map<String, Map<?, ?>> menuByXmlid(Env env) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(env).get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menus.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        return byXmlid;
    }

    @Test("Given the ai addon package is installed with web; when I load the provider views, window action and menu and manage providers through the webclient; then list, form and search views expose provider fields without listing access tokens, the provider window action and nested AI menu resolve, and valid providers store normalized URLs, model defaults and timeouts while invalid or conflicting providers are rejected without writes")
    public void providerViewsActionMenuCrudAndValidation() throws Exception {
        Runtime r = new Runtime();
        for (String xmlid : List.of("ai.view_ai_provider_list", "ai.view_ai_provider_form",
                "ai.view_ai_provider_search"))
            notNull(XmlIds.find(r.env, xmlid), "missing AI provider view xmlid: " + xmlid);
        notNull(r.mgr.current().model(AiDefs.PROVIDER), "provider model exists");
        WebApp app = new WebApp(r.mgr, r.store, r.modules, new AclService());

        WebApp.Response loadedViews = app.handle("GET", "/web/dataset/load_views",
                "model=" + AiDefs.PROVIDER + "&views=list,form,search");
        eq(loadedViews.status(), 200);
        Map<?, ?> views = (Map<?, ?>) Json.object(loadedViews.body()).get("views");
        String listArch = String.valueOf(((Map<?, ?>) views.get("list")).get("arch"));
        String formArch = String.valueOf(((Map<?, ?>) views.get("form")).get("arch"));
        String searchArch = String.valueOf(((Map<?, ?>) views.get("search")).get("arch"));
        for (String field : List.of("name", "url", "model", "timeout_millis", "active"))
            isTrue(listArch.contains("name=\"" + field + "\""),
                    "provider list must expose " + field);
        isFalse(listArch.contains("access_token"), "list must not expose access tokens");
        isFalse(searchArch.contains("access_token"), "search must not expose access tokens");
        for (String field : List.of("name", "description", "url", "model", "access_token",
                "timeout_millis", "active"))
            isTrue(formArch.contains("name=\"" + field + "\""),
                    "provider form must expose " + field);

        WebApp.Response actionLoader = app.handle("GET", "/web/action/load",
                "xmlid=ai.action_ai_provider");
        eq(actionLoader.status(), 200);
        Map<String, Object> action = Json.object(actionLoader.body());
        eq(action.get("type"), "ir.actions.act_window");
        eq(action.get("res_model"), AiDefs.PROVIDER);
        eq(action.get("executable"), true);
        int actionId = ((Number) action.get("id")).intValue();
        String viewMode = String.valueOf(action.get("view_mode"));
        isTrue(viewMode.contains("list") && viewMode.contains("form")
                && viewMode.contains("search"), viewMode);

        Map<String, Map<?, ?>> byXmlid = menuByXmlid(r.env);
        isTrue(byXmlid.containsKey("ai.menu_ai_providers"), "missing AI provider menu");
        eq(byXmlid.get("ai.menu_ai_providers").get("action_model"), "ir.actions.act_window");
        eq(byXmlid.get("ai.menu_ai_providers").get("action_id"), actionId);

        String providerUrl = "http://127.0.0.1:8080/v1/chat/completions";
        Map<String, Object> createVals = providerVals("local_review", "  " + providerUrl + " ",
                "", "  tok-local  ", 15000);
        WebApp.Response created = createViaWeb(app, createVals);
        eq("provider create status", created.status(), 200);
        int providerId = ((Number) Json.object(created.body()).get("result")).intValue();
        eq(r.env.read(AiDefs.PROVIDER, providerId, "url"), providerUrl);
        eq(r.env.read(AiDefs.PROVIDER, providerId, "model"), "default");
        eq(r.env.read(AiDefs.PROVIDER, providerId, "description"),
                "Managed provider local_review");
        eq(r.env.read(AiDefs.PROVIDER, providerId, "timeout_millis"), 15000);
        eq(r.env.read(AiDefs.PROVIDER, providerId, "access_token"), "tok-local");
        eq(r.env.read(AiDefs.PROVIDER, providerId, "active"), true);

        Map<String, Object> minimal = new LinkedHashMap<>();
        minimal.put("name", "minimal_provider");
        minimal.put("url", "https://example.test/v1/chat/completions");
        WebApp.Response minimalCreated = createViaWeb(app, minimal);
        eq("minimal provider create status", minimalCreated.status(), 200);
        int minimalId = ((Number) Json.object(minimalCreated.body()).get("result")).intValue();
        eq(r.env.read(AiDefs.PROVIDER, minimalId, "model"), "default");
        eq(r.env.read(AiDefs.PROVIDER, minimalId, "timeout_millis"), 30000);
        isNull(r.env.read(AiDefs.PROVIDER, minimalId, "access_token"));
        eq(r.env.read(AiDefs.PROVIDER, minimalId, "active"), true);

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("description", "Updated provider");
        update.put("model", "updated-model");
        update.put("timeout_millis", 20000);
        WebApp.Response written = writeViaWeb(app, providerId, update);
        eq("provider write status", written.status(), 200);
        eq(r.env.read(AiDefs.PROVIDER, providerId, "description"), "Updated provider");
        eq(r.env.read(AiDefs.PROVIDER, providerId, "model"), "updated-model");
        eq(r.env.read(AiDefs.PROVIDER, providerId, "timeout_millis"), 20000);
        eq("write without access_token keeps the token",
                r.env.read(AiDefs.PROVIDER, providerId, "access_token"), "tok-local");

        Map<String, Object> other = providerVals("other_provider", providerUrl, "m", null, null);
        int otherId = ((Number) Json.object(createViaWeb(app, other).body())
                .get("result")).intValue();
        WebApp.Response renameDuplicate = writeViaWeb(app, otherId,
                Map.of("name", "local_review"));
        eq("duplicate rename status", renameDuplicate.status(), 400);
        isTrue(String.valueOf(renameDuplicate.body()).contains("duplicate AI provider"),
                renameDuplicate.body());
        eq(r.env.read(AiDefs.PROVIDER, otherId, "name"), "other_provider");

        WebApp.Response badWriteUrl = writeViaWeb(app, providerId,
                Map.of("url", "ftp://example.test/v1"));
        eq("invalid URL write status", badWriteUrl.status(), 400);
        isTrue(String.valueOf(badWriteUrl.body()).contains("http(s)"), badWriteUrl.body());
        eq(r.env.read(AiDefs.PROVIDER, providerId, "url"), providerUrl);

        List<Map<String, Object>> invalidCreates = new ArrayList<>();
        Map<String, Object> missingUrl = providerVals("missing_url", "", null, null, null);
        invalidCreates.add(missingUrl);
        invalidCreates.add(providerVals("bad_scheme", "ftp://example.test/v1", null, null, null));
        invalidCreates.add(providerVals("with_credentials",
                "http://user:pass@example.test/v1", null, null, null));
        invalidCreates.add(providerVals("too_long_url",
                "http://example.test/" + "a".repeat(2_100), null, null, null));
        invalidCreates.add(providerVals("Bad Name", providerUrl, null, null, null));
        invalidCreates.add(providerVals("low_timeout", providerUrl, null, null, 99));
        invalidCreates.add(providerVals("high_timeout", providerUrl, null, null, 600001));
        invalidCreates.add(providerVals("bad_token", providerUrl, null, "bad\ntoken", null));
        invalidCreates.add(providerVals("scripted", providerUrl, null, null, null));
        invalidCreates.add(providerVals("local_review", providerUrl, null, null, null));
        List<String> fragments = List.of("URL is required", "http(s) URL",
                "must not embed credentials", "URL is too long", "invalid AI provider name",
                "out of range", "out of range", "invalid AI provider access token",
                "already declared by an addon", "duplicate AI provider");
        int beforeCount = r.env.search(AiDefs.PROVIDER, List.of()).size();
        for (int i = 0; i < invalidCreates.size(); i++) {
            WebApp.Response rejected = createViaWeb(app, invalidCreates.get(i));
            eq("invalid provider create #" + i + " status", rejected.status(), 400);
            isTrue(String.valueOf(rejected.body()).contains(fragments.get(i)),
                    "index " + i + " body: " + rejected.body());
        }
        eq("rejected providers must not be written",
                r.env.search(AiDefs.PROVIDER, List.of()).size(), beforeCount);
        eq("duplicate provider count", r.env.search(AiDefs.PROVIDER,
                List.of(List.of("name", "=", "local_review"))).size(), 1);
        eq("addon provider name is not stored", r.env.search(AiDefs.PROVIDER,
                List.of(List.of("name", "=", "scripted"))).size(), 0);
    }

    @Test("Given the ai addon installed with the provider masking key and an ACL-granted restricted reader; when providers are created with and without access tokens and read by superuser and restricted users; then stored access tokens contain only AES-GCM envelopes and diagnostics never render plaintext tokens, restricted reads return masked placeholders while superuser reads resolve the original token, and removing the masking key makes protected token reads, writes and stored provider resolution fail closed")
    public void providerTokensEncryptedMaskedAndFailClosed() throws Exception {
        Runtime r = new Runtime();
        int group = BddSupport.resGroup(r.env, "AI Provider Readers", null);
        r.env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "ai.provider reader", "model_id", modelId(r.env, AiDefs.PROVIDER),
                "group_id", group, "perm_read", true, "perm_write", false,
                "perm_create", false, "perm_unlink", false, "active", true));
        int currency = BddSupport.resCurrency(r.env, "EUR", "E");
        int company = BddSupport.resCompany(r.env, "Beta", currency);
        int readerUid = BddSupport.resUser(r.env, "provider_reader", "Reader", company,
                List.of(group));
        Env reader = new Env(r.mgr.current(), r.store, readerUid, new AclService());

        String providerUrl = "http://127.0.0.1:8080/v1/chat/completions";
        int vaultId = createViaLayer(r.env, providerVals("local_vault", providerUrl,
                "vault-model", TOKEN, 5000));
        int tokenlessId = createViaLayer(r.env, providerVals("tokenless_provider",
                providerUrl, "plain-model", null, null));

        Map<String, Object> stored = r.store.get(AiDefs.PROVIDER, vaultId);
        Object storedToken = stored.get("access_token");
        isTrue(String.valueOf(storedToken).startsWith("v1:" + KEY_ID + ":")
                        && String.valueOf(storedToken).length() > ("v1:" + KEY_ID + ":").length(),
                String.valueOf(storedToken));
        isFalse(String.valueOf(stored).contains(TOKEN), String.valueOf(stored));
        isNull("tokenless provider stores null", r.store.get(AiDefs.PROVIDER, tokenlessId)
                .get("access_token"));

        eq("superuser reads the original token",
                r.env.read(AiDefs.PROVIDER, vaultId, "access_token"), TOKEN);
        eq("restricted readers receive a masked placeholder",
                reader.read(AiDefs.PROVIDER, vaultId, "access_token"), "******");
        Map<String, Object> readerRow = reader.searchRead(AiDefs.PROVIDER,
                List.of(List.of("id", "=", vaultId)),
                List.of("name", "url", "access_token")).get(0);
        eq(readerRow.get("access_token"), "******");
        eq(readerRow.get("url"), providerUrl);
        eq(readerRow.get("name"), "local_vault");

        AiProviderConfig config = AgentProviderService.require(r.env, "local_vault");
        eq(config.url(), providerUrl);
        eq(config.model(), "vault-model");
        eq(config.accessToken(), TOKEN);
        eq(config.timeoutMillis(), 5000);
        isTrue(config.hasAccessToken(), "runtime config exposes token existence only");
        isFalse(config.toString().contains(TOKEN), config.toString());
        isTrue(config.toString().contains("accessToken=******"), config.toString());
        AiProviderConfig tokenless = AgentProviderService.require(r.env, "tokenless_provider");
        isFalse(tokenless.hasAccessToken(), "tokenless provider has no access token");
        isNull("tokenless provider resolution returns null token", tokenless.accessToken());

        Throwable diagnostic = throwsOf(IllegalArgumentException.class,
                () -> createViaLayer(r.env, providerVals("leaky_provider",
                        "ftp://example.test/v1", null, "diagnostic-secret-token", null)));
        isFalse(String.valueOf(diagnostic.getMessage()).contains("diagnostic-secret-token"),
                String.valueOf(diagnostic.getMessage()));

        MaskingService.removeKey(KEY_ID);
        throwsOf(MaskingService.MaskingException.class,
                () -> r.env.read(AiDefs.PROVIDER, vaultId, "access_token"));
        throwsOf(MaskingService.MaskingException.class,
                () -> createViaLayer(r.env, providerVals("blocked_provider",
                        providerUrl, "blocked-model", "blocked-token", null)));
        throwsOf(MaskingService.MaskingException.class, () -> AgentProviderService.stored(r.env));
        throwsOf(MaskingService.MaskingException.class,
                () -> AgentProviderService.require(r.env, "local_vault"));
        throwsOf(MaskingService.MaskingException.class,
                () -> AgentService.provider(r.env, enabledConfig(), "local_vault"));
        throwsOf(MaskingService.MaskingException.class,
                () -> r.env.invoke(AiDefs.PROVIDER, List.of(vaultId), "write",
                        List.of(vaultId), Map.of("description", "blocked update")));
        eq("tokenless provider stays writable without a masking key",
                r.env.invoke(AiDefs.PROVIDER, List.of(tokenlessId), "write",
                        List.of(tokenlessId), Map.of("description", "still writable")), true);
        eq(r.env.read(AiDefs.PROVIDER, tokenlessId, "description"), "still writable");

        isTrue(jodoo.host.AiProviderComposition.registerKey("host-provider-key"),
                "host composition registers provided key material");
        isTrue(MaskingService.hasKey(KEY_ID), "host key registers the masking key");
        throwsOf(MaskingService.MaskingException.class,
                () -> r.env.read(AiDefs.PROVIDER, vaultId, "access_token"));
        throwsOf(IllegalArgumentException.class,
                () -> jodoo.host.AiProviderComposition.keyMaterial("k".repeat(257)));
    }

    @Test("Given the ai addon installed with a validated active stored provider pointing at a loopback endpoint; when the runtime resolves the stored provider by name and advances an agent run and durable session through it; then the OpenAI-compatible client posts the stored model and bearer access token to the stored URL, the run and durable session record the stored provider name and return its answer, and inactive stored providers are hidden from resolution")
    public void storedProviderDrivesRuntimeAndSession() throws Exception {
        Runtime r = new Runtime();
        List<String> bodies = new ArrayList<>();
        List<String> auths = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            auths.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = ("{\"choices\":[{\"message\":{\"content\":"
                    + "\"stored provider answer\"}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v1/chat/completions";
            int activeId = createViaLayer(r.env, providerVals("local_openai", endpoint,
                    "custom-model", TOKEN, 5000));
            Map<String, Object> inactiveVals = providerVals("sleeping_provider", endpoint,
                    "sleeping-model", "sleeping-token", 5000);
            inactiveVals.put("active", false);
            createViaLayer(r.env, inactiveVals);

            List<AiProviderConfig> stored = AgentProviderService.stored(r.env);
            eq(stored.size(), 1);
            eq(stored.get(0).name(), "local_openai");
            eq(stored.get(0).url(), endpoint);
            eq(stored.get(0).model(), "custom-model");
            eq(stored.get(0).accessToken(), TOKEN);
            eq(stored.get(0).timeoutMillis(), 5000);
            throwsOf(IllegalArgumentException.class,
                    () -> AgentService.provider(r.env, enabledConfig(), "sleeping_provider"));

            ModelProvider resolved = AgentService.provider(r.env, enabledConfig(),
                    "local_openai");
            isTrue(resolved instanceof OpenAiModelProvider, "stored provider is OpenAI-compatible");
            AgentLoop.Result run = AgentService.start(r.env, "Stored prompt",
                    enabledConfig(), "local_openai");
            eq(run.status(), "done");
            eq(run.output(), "stored provider answer");
            eq(run.iterations(), 1);
            eq(auths.size(), 1);
            eq("stored bearer token is sent",
                    auths.get(0), "Bearer " + TOKEN);
            isTrue(bodies.get(0).contains("\"model\":\"custom-model\""), bodies.get(0));

            AgentSessionService.Session session = AgentService.startSession(r.env,
                    "Session prompt", enabledConfig(), "driver", 1_000L);
            eq("default session resolution records the generation provider name",
                    session.providerName(), "scripted");
            r.env.write(AgentDefs.SESSION, List.of(session.id()),
                    Map.of("provider_name", "local_openai"));
            AgentSessionService.StepResult step = AgentService.advance(r.env, session.id(),
                    enabledConfig(), "driver", 2_000L);
            eq(step.state(), "done");
            eq(step.output(), "stored provider answer");
            eq(step.iterations(), 1);
            eq(r.env.read(AgentDefs.SESSION, session.id(), "provider_name"), "local_openai");
            eq(auths.size(), 2);
            eq(auths.get(1), "Bearer " + TOKEN);
            isTrue(bodies.get(1).contains("\"model\":\"custom-model\""), bodies.get(1));
            isTrue(activeId > 0, "stored provider persists");
        } finally {
            server.stop(0);
        }
    }

    @Test("Given the ai addon installed with an active stored provider and provider management UI; when the ai addon is uninstalled; then the provider model, views, action and menu are withdrawn and stored providers no longer resolve")
    public void uninstallWithdrawsProviderManagementAndResolution() throws Exception {
        Runtime r = new Runtime();
        int providerId = createViaLayer(r.env, providerVals("uninstall_provider",
                "http://127.0.0.1:8080/v1/chat/completions", "m", TOKEN, 5000));
        notNull("provider views exist before uninstall",
                XmlIds.find(r.env, "ai.view_ai_provider_form"));
        notNull("provider action exists before uninstall",
                XmlIds.find(r.env, "ai.action_ai_provider"));
        notNull(r.mgr.current().model(AiDefs.PROVIDER),
                "provider model exists before uninstall");
        isTrue(AgentService.provider(r.env, enabledConfig(), "uninstall_provider")
                instanceof OpenAiModelProvider, "stored provider resolves before uninstall");

        r.modules.uninstall("ai");
        Env after = new Env(r.mgr.current(), r.store);
        isNull("provider model withdrawn", r.mgr.current().model(AiDefs.PROVIDER));
        isNull("provider list view withdrawn", XmlIds.find(after, "ai.view_ai_provider_list"));
        isNull("provider form view withdrawn", XmlIds.find(after, "ai.view_ai_provider_form"));
        isNull("provider search view withdrawn", XmlIds.find(after, "ai.view_ai_provider_search"));
        isNull("provider action withdrawn", XmlIds.find(after, "ai.action_ai_provider"));
        isNull("provider menu withdrawn", XmlIds.find(after, "ai.menu_ai_providers"));
        isNull("provider menu node withdrawn", menuByXmlid(after).get("ai.menu_ai_providers"));
        isNull("owned provider row cleaned up", r.store.get(AiDefs.PROVIDER, providerId));
        eq("stored providers no longer resolve", AgentProviderService.stored(after).size(), 0);
        throwsOf(IllegalArgumentException.class,
                () -> AgentProviderService.require(after, "uninstall_provider"));
        throwsOf(IllegalArgumentException.class,
                () -> AgentService.provider(after, enabledConfig(), "uninstall_provider"));
    }
}
