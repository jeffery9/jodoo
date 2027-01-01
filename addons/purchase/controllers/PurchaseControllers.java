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
                                invoke(env, req, "action_post_bill")));
    }

    private static Object invoke(Env env, AddonController.Request req, String method)
            throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("purchase.order", List.of(id), method);
    }
}
