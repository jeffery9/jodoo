package jodoo.addons.sale.controllers;

import jodoo.core.http.Controller;
import jodoo.core.http.route;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;

import java.util.List;
import java.util.Map;

/** Odoo-style HTTP controller routes for the {@code sale} addon. */
public final class SaleControllers extends Controller implements AddonCode {
    @Override
    public String addon() { return "sale"; }

    @Override
    public List<Class<? extends Controller>> controllerClasses() {
        return List.of(SaleControllers.class);
    }

    @route(value = "/sale/order/<int:id>/deliver", type = "json", methods = {"POST"})
    public Object deliver(AddonController.Request req) throws Exception {
        return invoke(req, "action_deliver", body(req));
    }

    @route(value = "/sale/order/<int:id>/create_invoice", type = "json", methods = {"POST"})
    public Object createInvoice(AddonController.Request req) throws Exception {
        return invoke(req, "action_create_invoice");
    }

    @route(value = "/sale/order/<int:id>/post_invoice", type = "json", methods = {"POST"})
    public Object postInvoice(AddonController.Request req) throws Exception {
        return invoke(req, "action_post_invoice");
    }

    @route(value = "/sale/order/<int:id>/create_down_payment", type = "json", methods = {"POST"})
    public Object createDownPayment(AddonController.Request req) throws Exception {
        return invoke(req, "action_create_down_payment_invoice", body(req));
    }

    @route(value = "/sale/order/<int:id>/register_prepayment", type = "json", methods = {"POST"})
    public Object registerPrepayment(AddonController.Request req) throws Exception {
        return invoke(req, "action_register_prepayment", body(req));
    }

    @route(value = "/sale/order/<int:id>/reconcile_payments", type = "json", methods = {"POST"})
    public Object reconcilePayments(AddonController.Request req) throws Exception {
        return invoke(req, "action_reconcile_payments", body(req));
    }

    private Object invoke(AddonController.Request req, String method, Object... args)
            throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return request().env().invoke("sale.order", List.of(id), method, args);
    }

    private static Map<String, Object> body(AddonController.Request req) {
        return req.body() == null ? Map.of() : req.body();
    }
}
