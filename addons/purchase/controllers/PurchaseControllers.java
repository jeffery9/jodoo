package jodoo.addons.purchase.controllers;

import jodoo.core.http.Controller;
import jodoo.core.http.route;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;

import java.util.List;
import java.util.Map;

/** Odoo-style HTTP controller routes for the {@code purchase} addon. */
public final class PurchaseControllers extends Controller implements AddonCode {
    @Override
    public String addon() { return "purchase"; }

    @Override
    public List<Class<? extends Controller>> controllerClasses() {
        return List.of(PurchaseControllers.class);
    }

    @route(value = "/purchase/order/<int:id>/create_bill", type = "json", methods = {"POST"})
    public Object createBill(AddonController.Request req) throws Exception {
        return invoke(req, "action_create_bill");
    }

    @route(value = "/purchase/order/<int:id>/post_bill", type = "json", methods = {"POST"})
    public Object postBill(AddonController.Request req) throws Exception {
        return invoke(req, "action_post_bill");
    }

    @route(value = "/purchase/order/<int:id>/register_payment", type = "json", methods = {"POST"})
    public Object registerPayment(AddonController.Request req) throws Exception {
        return invoke(req, "action_register_payment", body(req));
    }

    @route(value = "/purchase/order/<int:id>/reconcile_payments", type = "json", methods = {"POST"})
    public Object reconcilePayments(AddonController.Request req) throws Exception {
        return invoke(req, "action_reconcile_payments", body(req));
    }

    private Object invoke(AddonController.Request req, String method, Object... args)
            throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return request().env().invoke("purchase.order", List.of(id), method, args);
    }

    private static Map<String, Object> body(AddonController.Request req) {
        return req.body() == null ? Map.of() : req.body();
    }
}
