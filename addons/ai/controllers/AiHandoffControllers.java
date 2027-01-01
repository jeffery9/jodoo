package jodoo.addons.ai.controllers;

import jodoo.addons.ai.models.HandoffPageRuntime;
import jodoo.addons.ai.models.HandoffSurfaceDelivery;
import jodoo.core.http.Controller;
import jodoo.core.http.route;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.module.AddonRouter;

import java.util.List;

/**
 * Odoo-style HTTP controller routes for the {@code ai} addon Page Runtime and
 * Page API (JAH-API-001, JAH-RUN-001, JAH-RUN-002). Routes are declared with
 * all standard HTTP methods so unsupported methods receive RFC 9457 Problem
 * Details with an {@code Allow} header instead of a generic addon-router error.
 */
public final class AiHandoffControllers extends Controller implements AddonCode {
    @Override
    public String addon() { return "ai"; }

    @Override
    public List<Class<? extends Controller>> controllerClasses() {
        return List.of(AiHandoffControllers.class);
    }

    @route(value = HandoffSurfaceDelivery.DELIVER_ROUTE, type = "http", auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result deliver(AddonController.Request req) throws Exception {
        return wrap(HandoffSurfaceDelivery.deliver(request().env(), req));
    }

    @route(value = HandoffSurfaceDelivery.REDEEM_ROUTE, type = "http", auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result redeem(AddonController.Request req) throws Exception {
        return wrap(HandoffSurfaceDelivery.redeem(request().env(), req));
    }

    @route(value = HandoffSurfaceDelivery.EMBED_ROUTE, type = "http", auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result embed(AddonController.Request req) throws Exception {
        return wrap(HandoffSurfaceDelivery.embed(request().env(), req));
    }

    @route(value = HandoffSurfaceDelivery.STATUS_ROUTE, type = "http", auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result status(AddonController.Request req) throws Exception {
        return wrap(HandoffSurfaceDelivery.status(request().env(), req));
    }

    @route(value = HandoffPageRuntime.RUNTIME_JS_PATH, type = "http", auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result runtimeJs(AddonController.Request req) {
        return wrap(HandoffPageRuntime.asset("runtime.js", req));
    }

    @route(value = HandoffPageRuntime.RUNTIME_CSS_PATH, type = "http", auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result runtimeCss(AddonController.Request req) {
        return wrap(HandoffPageRuntime.asset("runtime.css", req));
    }

    @route(value = "/web/ai/handoff/<int:page_id>/<token>", type = "http", auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result shell(AddonController.Request req) {
        return wrap(HandoffPageRuntime.shell(request().env(), req));
    }

    @route(value = "/web/ai/handoff/<int:page_id>/<token>/document", type = "http",
            auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result document(AddonController.Request req) {
        return wrap(HandoffPageRuntime.document(request().env(), req));
    }

    @route(value = "/web/ai/handoff/<int:page_id>/<token>/describe", type = "http",
            auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result describe(AddonController.Request req) {
        return wrap(HandoffPageRuntime.describe(request().env(), req));
    }

    @route(value = "/web/ai/handoff/<int:page_id>/<token>/call_kw", type = "http",
            auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result callKw(AddonController.Request req) {
        return wrap(HandoffPageRuntime.callKw(request().env(), req));
    }

    @route(value = "/web/ai/handoff/<int:page_id>/<token>/complete", type = "http",
            auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result complete(AddonController.Request req) {
        return wrap(HandoffPageRuntime.complete(request().env(), req));
    }

    @route(value = "/web/ai/handoff/<int:page_id>/<token>/revoke", type = "http",
            auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result revoke(AddonController.Request req) {
        return wrap(HandoffPageRuntime.revoke(request().env(), req));
    }

    @route(value = "/web/ai/handoff/<int:page_id>/<token>/receipt", type = "http",
            auth = "public",
            methods = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"})
    public AddonRouter.Result receipt(AddonController.Request req) {
        return wrap(HandoffPageRuntime.receipt(request().env(), req));
    }

    private static AddonRouter.Result wrap(HandoffPageRuntime.Response runtime) {
        return new AddonRouter.Result(runtime.status(), runtime.contentType(),
                runtime.body(), runtime.headers());
    }
}
