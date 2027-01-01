package jodoo.addons.purchase.controllers;

import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.util.List;

/** HTTP routes for billing purchase orders directly through {@code account}. */
public final class PurchaseControllers implements AddonCode {
    @Override
    public String addon() { return "purchase"; }

    @Override
    public List<AddonController> controllers() {
        return List.of(
                AddonController.code("purchase", "/purchase/order/<int:id>/create_bill",
                        List.of("POST"), "user", "json", null, (env, req) ->
                                invoke(env, req, "action_create_bill")),
                AddonController.code("purchase", "/purchase/order/<int:id>/post_bill",
                        List.of("POST"), "user", "json", null, (env, req) ->
                                invoke(env, req, "action_post_bill")),
                AddonController.code("purchase", "/purchase/order/<int:id>/register_payment",
                        List.of("POST"), "user", "json", null, (env, req) ->
                                invoke(env, req, "action_register_payment", body(req))),
                AddonController.code("purchase", "/purchase/order/<int:id>/reconcile_payments",
                        List.of("POST"), "user", "json", null, (env, req) ->
                                invoke(env, req, "action_reconcile_payments", body(req))));
    }

    private static Object invoke(Env env, AddonController.Request req, String method,
                                 Object... args) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("purchase.order", List.of(id), method, args);
    }

    private static java.util.Map<String, Object> body(AddonController.Request req) {
        return req.body() == null ? java.util.Map.of() : req.body();
    }
}
