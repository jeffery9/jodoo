package jodoo.addons.sale.controllers;

import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.util.List;

/** HTTP routes for invoicing sales orders directly through {@code account}. */
public final class SaleControllers implements AddonCode {
    @Override
    public String addon() { return "sale"; }

    @Override
    public List<AddonController> controllers() {
        return List.of(
                AddonController.code("sale", "/sale/order/<int:id>/create_invoice", List.of("POST"),
                        "user", "json", null, (env, req) ->
                                invoke(env, req, "action_create_invoice")),
                AddonController.code("sale", "/sale/order/<int:id>/post_invoice", List.of("POST"),
                        "user", "json", null, (env, req) ->
                                invoke(env, req, "action_post_invoice")));
    }

    private static Object invoke(Env env, AddonController.Request req, String method)
            throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("sale.order", List.of(id), method);
    }
}
