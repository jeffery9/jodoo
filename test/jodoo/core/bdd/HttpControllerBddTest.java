package jodoo.core.bdd;

import jodoo.core.expr.Values;
import jodoo.core.http.Controller;
import jodoo.core.http.ControllerRegistry;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.Response;
import jodoo.core.http.RpcServer;
import jodoo.core.http.SessionStore;
import jodoo.core.http.request;
import jodoo.core.http.route;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonController;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.AddonRouter;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.PublicUserService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Test;
import jodoo.core.worker.WorkerDefs;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/http_controller.feature. */
public class HttpControllerBddTest {
    private RegistryManager mgr;
    private Store store;

    @Before
    public void setup() {
        mgr = RegistryPresets.withResModels(WorkerDefs.defs());
        store = new MemoryStore();
        new ModuleManager(mgr, store);
        request.clear();
    }

    /** Odoo-style controller used by the scenarios. */
    public static final class DemoController extends Controller {
        @route(value = "/demo/greet/<int:id>", auth = "none", type = "http", methods = {"GET", "POST"})
        public Response greet() {
            return request().make_response(
                    "id=" + request().params().get("id") + ";method=" + request().httprequest().method(),
                    List.<String[]>of(new String[]{"X-Demo", "ok"}), 201, "text/plain; charset=utf-8")
                    .set_cookie("demo", "1", Map.of("httponly", true, "samesite", "Lax"))
                    .delete_cookie("old");
        }

        @route(value = "/demo/context", auth = "none", type = "http", csrf = false)
        public Response context() {
            String token = request().csrf_token();
            String cookie = request().httprequest().cookies().getOrDefault("sid", "none");
            return request().make_response("token=" + token + ";cookie=" + cookie
                    + ";param=" + request().params().get("name"));
        }

        @route(value = "/demo/raw", auth = "none", type = "http")
        public Response raw() {
            return request().make_response(request().httprequest().get_data() + "|"
                    + request().httprequest().remote_addr() + "|"
                    + request().httprequest().param("id"));
        }

        @route(value = "/demo/json", auth = "none", type = "json")
        public Response jsonReply() {
            return request().make_json_response(Map.of("ok", true), 202);
        }

        @route(value = "/demo/redirect", auth = "none", type = "http")
        public Response redirectReply() {
            return request().redirect("/demo/greet/1", 302);
        }
    }

    /** Invalid controller used to verify bounded compile-time rejection. */
    public static final class InvalidController extends Controller {
        @route(value = "/bad/website", auth = "none", website = true)
        public Response badWebsite() { return new Response("bad"); }

        @route(value = "/bad/auth", auth = "superuser")
        public Response badAuth() { return new Response("bad"); }
    }

    private static AddonRouter.Result call(AddonController c, String method, String path,
                                           Map<String, String> query, Map<String, Object> body,
                                           Map<String, String> headers, String rawBody) throws Exception {
        return (AddonRouter.Result) c.handler.handle(null, new AddonController.Request(
                "demo", c.route, method, c.match(path), query, body, 0, headers, 0,
                rawBody, path, "127.0.0.1"));
    }

    @Test("Given an addon Controller with a @route method returning a Response; when the route is dispatched through AddonRouter; then the response carries the requested status, headers, body and Set-Cookie values")
    public void responseWithHeadersAndCookies() throws Exception {
        List<AddonController> routes = ControllerRegistry.from(DemoController.class, "demo");
        eq(5, routes.size());
        AddonController greet = routes.stream().filter(c -> c.route.equals("/demo/greet/<int:id>"))
                .findFirst().orElse(null);
        notNull(greet);
        isTrue(greet.csrf);
        isTrue(greet.allows("GET"));
        isTrue(greet.allows("POST"));
        AddonRouter.Result r = call(greet, "GET", "/demo/greet/42", Map.of(), Map.of(), Map.of(), null);
        eq(201, r.status());
        eq("text/plain; charset=utf-8", r.contentType());
        eq("id=42;method=GET", r.body());
        eq("ok", r.headers().get("X-Demo"));
        eq(2, r.setCookies().size());
        isTrue(r.setCookies().get(0).contains("demo=1"));
        isTrue(r.setCookies().get(0).contains("HttpOnly"));
        isTrue(r.setCookies().get(1).contains("Max-Age=0"));
    }

    @Test("Given an addon Controller with a @route method reading request accessors; when the route is dispatched with path, query and body parameters; then request.params merges those parameters and request.httprequest exposes method and cookies; and request current is cleared after dispatch")
    public void requestFacadeAndThreadCleanup() throws Exception {
        AddonController ctx = ControllerRegistry.from(DemoController.class, "demo").stream()
                .filter(c -> c.route.equals("/demo/context")).findFirst().orElse(null);
        notNull(ctx);
        isFalse(ctx.csrf);
        AddonRouter.Result r = call(ctx, "POST", "/demo/context", Map.of("name", "alice"),
                Map.of("name", "bob"), Map.of("Cookie", "sid=abc123"), null);
        eq("token=;cookie=abc123;param=bob", r.body());
        throwsOf(IllegalStateException.class, request::current);
        AddonController raw = ControllerRegistry.from(DemoController.class, "demo").stream()
                .filter(c -> c.route.equals("/demo/raw")).findFirst().orElse(null);
        AddonRouter.Result rr = call(raw, "POST", "/demo/raw", Map.of(), Map.of(),
                Map.of(), "payload");
        eq("payload|127.0.0.1|null", rr.body());
    }

    @Test("Given an addon Controller with @route methods returning JSON and redirect responses; when each route is dispatched; then the JSON reply has application/json content type and the redirect reply has a Location header")
    public void jsonAndRedirectResponses() throws Exception {
        List<AddonController> routes = ControllerRegistry.from(DemoController.class, "demo");
        AddonController json = routes.stream().filter(c -> c.route.equals("/demo/json"))
                .findFirst().orElse(null);
        AddonController redirect = routes.stream().filter(c -> c.route.equals("/demo/redirect"))
                .findFirst().orElse(null);
        notNull(json);
        notNull(redirect);
        AddonRouter.Result jr = call(json, "GET", "/demo/json", Map.of(), Map.of(), Map.of(), null);
        eq(202, jr.status());
        eq("application/json; charset=utf-8", jr.contentType());
        isTrue(jr.body().contains("\"ok\":true"));
        AddonRouter.Result rr = call(redirect, "GET", "/demo/redirect", Map.of(), Map.of(),
                Map.of(), null);
        eq(302, rr.status());
        eq("/demo/greet/1", rr.headers().get("Location"));
    }

    @Test("Given a controller declaration using Odoo keys csrf, website and static; when the declaration is parsed; then the known keys are accepted and unknown or reserved keys fail with a bounded error")
    public void declarativeOdooKeyParity() {
        AddonController c = AddonController.fromMap("demo", Map.of(
                "route", "/demo/ping", "methods", List.of("GET"),
                "auth", "none", "type", "json", "csrf", false,
                "website", false, "static", false, "result", "pong"));
        eq("/demo/ping", c.route);
        isFalse(c.csrf);
        throwsOf(IllegalArgumentException.class, () -> AddonController.fromMap("demo",
                Map.of("route", "/demo/x", "unknown_key", 1)));
        throwsOf(IllegalArgumentException.class, () -> AddonController.fromMap("demo",
                Map.of("route", "/demo/x", "website", true)));
    }

    @Test("Given a Controller subclass declaring an invalid route or reserved website flag; when the routes are compiled; then a bounded IllegalArgumentException is raised without registering a route")
    public void invalidRouteDeclarationFailsClosed() {
        throwsOf(IllegalArgumentException.class,
                () -> ControllerRegistry.from(InvalidController.class, "demo"));
    }

    /** Installs the project addon behind a strict RpcServer with ACL and session auth. */
    private static final class StrictFixture {
        final RegistryManager mgr;
        final Store store;
        final ModuleManager modules;
        final SessionStore sessions;
        final RpcServer server;
        final Env env;

        StrictFixture() throws Exception {
            mgr = RegistryPresets.withResModels(WorkerDefs.defs());
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            modules = new ModuleManager(mgr, store);
            AddonPackage.registerAll(modules);
            modules.install("project");
            sessions = new SessionStore(60_000, false);
            server = new RpcServer(mgr, store, modules, true, true, true, null,
                    new jodoo.core.ir.AclService()).withAuth(sessions, "user");
            env = new Env(mgr.current(), store);
        }

        String cookie(SessionStore.Session session) { return "session_id=" + session.id(); }

        String csrf(SessionStore.Session session) {
            return String.valueOf(session.context().get("csrf_token"));
        }
    }

    private static Map<String, Object> assertProblem(RpcServer.Reply r, int status) {
        eq(status, r.status());
        eq("application/problem+json; charset=utf-8", r.contentType());
        Map<String, Object> problem = Json.object(r.json());
        eq(status, ((Number) problem.get("status")).intValue());
        isTrue(problem.containsKey("type"));
        isTrue(problem.containsKey("title"));
        isTrue(problem.containsKey("detail"));
        return problem;
    }

    @Test("Given a strict RpcServer with the project addon installed; when a user-auth route is called without a session or with a client-supplied uid; then the reply is 401 Problem Details and never executes as the supplied uid")
    public void strictUserAuthRequiresSessionDerivedUid() throws Exception {
        StrictFixture f = new StrictFixture();
        int task = f.env.create("project.task", Map.of("name", "Guarded"));
        String path = "/project/task/" + task + "/done";
        assertProblem(f.server.handleWeb("POST", path, "uid=1", "{\"uid\":1}", null), 401);
        eq("todo", f.env.read("project.task", task, "state"));

        SessionStore.Session session = f.sessions.create(2, Map.of());
        Map<String, String> headers = Map.of("X-CSRF-Token", f.csrf(session),
                "Sec-Fetch-Site", "same-origin");
        assertProblem(f.server.handleWeb("POST", path, "uid=1",
                "{\"uid\":1,\"context\":{\"uid\":1}}", f.cookie(session), headers), 403);
        eq("todo", f.env.read("project.task", task, "state"));
    }

    @Test("Given a strict RpcServer with ACL enabled and the project addon installed; when a public route is called; then it executes under the non-superuser public uid and is denied by ACL when ungranted")
    public void strictPublicAuthUsesNonSuperuserPrincipal() throws Exception {
        StrictFixture f = new StrictFixture();
        isTrue(Env.PUBLIC_UID > 0 && Env.PUBLIC_UID != Env.SUPERUSER_ID);
        f.env.invoke("project.task", List.of(), "board_summary");
        assertProblem(f.server.handleWeb("GET", "/project/board/summary", null, null, null), 403);
        Map<String, Object> grant = new LinkedHashMap<>();
        grant.put("name", "public task read");
        grant.put("model_id", BddSupport.modelId(f.env, "project.task"));
        grant.put("active", true);
        grant.put("perm_read", true);
        f.env.create(AclDefs.IR_MODEL_ACCESS, grant);
        RpcServer.Reply allowed = f.server.handleWeb("GET", "/project/board/summary", null, null, null);
        eq(200, allowed.status());
        isTrue(allowed.json().contains("by_state"), allowed.json());
    }

    @Test("Given a strict RpcServer with an authenticated session; when an unsafe user-auth route is called without a valid CSRF token or with a cross-site request; then the reply is 403 Problem Details; And with a valid session CSRF token and same-origin headers the route succeeds")
    public void csrfProtectsUnsafeUserRoutes() throws Exception {
        StrictFixture f = new StrictFixture();
        int task = f.env.create("project.task", Map.of("name", "CSRF"));
        String path = "/project/task/" + task + "/done";
        SessionStore.Session session = f.sessions.create(1, Map.of());
        String cookie = f.cookie(session);
        String token = f.csrf(session);
        isTrue(token != null && token.length() >= 32);

        assertProblem(f.server.handleWeb("POST", path, null, null, cookie), 403);
        assertProblem(f.server.handleWeb("POST", path, null, null, cookie,
                Map.of("X-CSRF-Token", "wrong", "Sec-Fetch-Site", "same-origin")), 403);
        assertProblem(f.server.handleWeb("POST", path, null, null, cookie,
                Map.of("X-CSRF-Token", token, "Sec-Fetch-Site", "cross-site")), 403);
        assertProblem(f.server.handleWeb("POST", path, null, null, cookie,
                Map.of("X-CSRF-Token", token, "Sec-Fetch-Site", "same-origin",
                        "Origin", "http://evil.example", "Host", "localhost:8069")), 403);
        eq("todo", f.env.read("project.task", task, "state"));

        RpcServer.Reply ok = f.server.handleWeb("POST", path, null, null, cookie,
                Map.of("X-CSRF-Token", token, "Sec-Fetch-Site", "same-origin",
                        "Origin", "http://localhost:8069", "Host", "localhost:8069"));
        eq(200, ok.status());
        eq("done", f.env.read("project.task", task, "state"));
    }

    @Test("Given a strict RpcServer with the project addon installed; when an oversized body, duplicate query parameter or disallowed method is sent; then the reply is 413, 400 or 405 Problem Details without leaking internals")
    public void boundedRequestParsingAndProblemDetails() throws Exception {
        StrictFixture f = new StrictFixture();
        int task = f.env.create("project.task", Map.of("name", "Bounded"));
        String path = "/project/task/" + task + "/done";
        SessionStore.Session session = f.sessions.create(1, Map.of());
        Map<String, String> headers = Map.of("X-CSRF-Token", f.csrf(session),
                "Sec-Fetch-Site", "same-origin");

        Map<String, Object> tooLarge = assertProblem(f.server.handleWeb("POST", path, null,
                "x".repeat(1024 * 1024 + 1), f.cookie(session), headers), 413);
        Map<String, Object> duplicate = assertProblem(f.server.handleWeb("POST", path, "a=1&a=2",
                null, f.cookie(session), headers), 400);
        Map<String, Object> wrongMethod = assertProblem(f.server.handleWeb("GET", path, null, null,
                f.cookie(session)), 405);
        for (Map<String, Object> problem : List.of(tooLarge, duplicate, wrongMethod)) {
            String wire = Json.stringify(problem);
            isFalse(wire.contains("Exception"), wire);
            isFalse(wire.contains("AddonRouter"), wire);
        }
    }

    @Test("Given a strict router with overlapping addon route patterns; when the routes are ordered; then more specific patterns win and duplicate pattern-method declarations fail closed")
    public void deterministicRouteSpecificityAndConflictRejection() {
        AddonController generic = AddonController.code("demo", "/demo/<name>", List.of("GET"),
                "none", "json", null, (env, req) -> "generic");
        AddonController literal = AddonController.code("demo", "/demo/special", List.of("GET"),
                "none", "json", null, (env, req) -> "literal");
        isTrue(AddonRouter.specificity(literal) > AddonRouter.specificity(generic));
        List<AddonController> ordered = new ArrayList<>(List.of(generic, literal));
        ordered.sort(Comparator.comparingInt(AddonRouter::specificity).reversed());
        eq("/demo/special", ordered.get(0).route);
        AddonRouter.checkConflicts(ordered);
        AddonController duplicate = AddonController.code("demo", "/demo/special", List.of("GET"),
                "none", "json", null, (env, req) -> "duplicate");
        throwsOf(IllegalArgumentException.class,
                () -> AddonRouter.checkConflicts(List.of(literal, duplicate)));
    }

    @Test("Given a strict RpcServer with res models and ACL enabled; when a public route is called for the first time; then base.public_user resolves to the non-interactive reserved public uid with base.group_public; And public ACL grants read-only access to the minimal public model set and denies writes and ungranted models")
    public void publicUserMaterializedWithMinimalAcl() throws Exception {
        StrictFixture f = new StrictFixture();
        Env root = f.env;
        isNull(XmlIds.find(root, PublicUserService.XMLID));
        f.server.handleWeb("GET", "/project/board/summary", null, null, null);

        XmlIds.Ref userRef = XmlIds.find(root, PublicUserService.XMLID);
        notNull(userRef);
        eq(ResDefs.RES_USERS, userRef.model());
        eq(Env.PUBLIC_UID, userRef.resId());
        eq(Env.PUBLIC_UID, PublicUserService.publicUid(root));
        XmlIds.Ref groupRef = XmlIds.find(root, PublicUserService.GROUP_XMLID);
        notNull(groupRef);
        Map<String, Object> user = root.store.get(ResDefs.RES_USERS, Env.PUBLIC_UID);
        notNull(user);
        eq(PublicUserService.LOGIN, user.get("login"));
        isNull(user.get("password"));
        isTrue(Values.idsOf(user.get("group_ids")).contains(groupRef.resId()));
        eq(401, f.server.handleWeb("POST", "/web/session/authenticate", null,
                "{\"params\":{\"login\":\"public\",\"password\":\"anything\"}}", null).status());

        Env publicEnv = new Env(root.reg, root.store, Env.PUBLIC_UID, new AclService());
        int partner = root.create(ResDefs.RES_PARTNER, Map.of("name", "Public Readable"));
        eq("Public Readable", publicEnv.read(ResDefs.RES_PARTNER, partner, "name"));
        AclService acl = new AclService();
        for (String model : PublicUserService.PUBLIC_READ_MODELS)
            acl.checkModel(publicEnv, model, "read");
        throwsOf(AccessError.class, () -> publicEnv.write(ResDefs.RES_PARTNER,
                List.of(partner), Map.of("name", "Denied")));
        throwsOf(AccessError.class, () -> publicEnv.create(ResDefs.RES_PARTNER,
                Map.of("name", "Denied")));
        int task = root.create("project.task", Map.of("name", "Ungranted"));
        throwsOf(AccessError.class, () -> publicEnv.read("project.task", task, "name"));
    }
}
