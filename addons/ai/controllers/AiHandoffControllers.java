package jodoo.addons.ai.controllers;

import jodoo.addons.ai.models.HandoffPageRuntime;
import jodoo.addons.ai.models.HandoffSurfaceDelivery;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.module.AddonRouter;

import java.util.List;

/**
 * Java implementation of the {@code ai} addon Page Runtime and Page API
 * controller routes (JAH-API-001, JAH-RUN-001, JAH-RUN-002). Every route is
 * backed by a Java handler that delegates to {@link HandoffPageRuntime}; the
 * routes are declared with all standard HTTP methods so unsupported methods
 * receive RFC 9457 Problem Details with an {@code Allow} header instead of a
 * generic addon-router error.
 */
public final class AiHandoffControllers implements AddonCode {
    private static final List<String> METHODS = List.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final String JSON = "application/json; charset=utf-8";
    private static final String HTML = "text/html; charset=utf-8";

    @Override
    public String addon() { return "ai"; }

    @Override
    public List<AddonController> controllers() {
        return List.of(
                route(HandoffSurfaceDelivery.DELIVER_ROUTE, JSON,
                        (env, req) -> HandoffSurfaceDelivery.deliver(env, req)),
                route(HandoffSurfaceDelivery.REDEEM_ROUTE, JSON,
                        (env, req) -> HandoffSurfaceDelivery.redeem(env, req)),
                route(HandoffSurfaceDelivery.EMBED_ROUTE, HTML,
                        (env, req) -> HandoffSurfaceDelivery.embed(env, req)),
                route(HandoffSurfaceDelivery.STATUS_ROUTE, JSON,
                        (env, req) -> HandoffSurfaceDelivery.status(env, req)),
                route(HandoffPageRuntime.RUNTIME_JS_PATH,
                        "application/javascript; charset=utf-8",
                        (env, req) -> HandoffPageRuntime.asset("runtime.js", req)),
                route(HandoffPageRuntime.RUNTIME_CSS_PATH, "text/css; charset=utf-8",
                        (env, req) -> HandoffPageRuntime.asset("runtime.css", req)),
                route("/web/ai/handoff/<int:page_id>/<token>", HTML,
                        (env, req) -> HandoffPageRuntime.shell(env, req)),
                route("/web/ai/handoff/<int:page_id>/<token>/document", HTML,
                        (env, req) -> HandoffPageRuntime.document(env, req)),
                route("/web/ai/handoff/<int:page_id>/<token>/describe", JSON,
                        (env, req) -> HandoffPageRuntime.describe(env, req)),
                route("/web/ai/handoff/<int:page_id>/<token>/call_kw", JSON,
                        (env, req) -> HandoffPageRuntime.callKw(env, req)),
                route("/web/ai/handoff/<int:page_id>/<token>/complete", JSON,
                        (env, req) -> HandoffPageRuntime.complete(env, req)),
                route("/web/ai/handoff/<int:page_id>/<token>/revoke", JSON,
                        (env, req) -> HandoffPageRuntime.revoke(env, req)),
                route("/web/ai/handoff/<int:page_id>/<token>/receipt", JSON,
                        (env, req) -> HandoffPageRuntime.receipt(env, req)));
    }

    private static AddonController route(String path, String contentType,
                                         AddonController.Handler handler) {
        return AddonController.code("ai", path, METHODS, "public", "http", contentType,
                (env, req) -> {
                    Object response = handler.handle(env, req);
                    if (response instanceof HandoffPageRuntime.Response runtime)
                        return new AddonRouter.Result(runtime.status(), runtime.contentType(),
                                runtime.body(), runtime.headers());
                    return response;
                });
    }
}
