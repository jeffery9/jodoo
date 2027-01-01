package jodoo.addons.account.controllers;

import jodoo.addons.account.models.AccountAnalyticService;
import jodoo.addons.account.models.AccountBankService;
import jodoo.addons.account.models.AccountPaymentService;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.addons.account.models.AccountReconcileService;
import jodoo.addons.account.models.AccountReportService;
import jodoo.core.http.Controller;
import jodoo.core.http.route;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Odoo-style HTTP controller routes for the {@code account} addon. */
public final class AccountControllers extends Controller implements AddonCode {
    @Override
    public String addon() { return "account"; }

    @Override
    public List<Class<? extends Controller>> controllerClasses() {
        return List.of(AccountControllers.class);
    }

    @route(value = "/account/ping", type = "json", auth = "none", methods = {"GET"})
    public Object ping() {
        return Map.of("status", "ok", "addon", "account", "engine", "java");
    }

    @route(value = "/account/report/general_ledger", type = "json", methods = {"GET"})
    public Object generalLedger(AddonController.Request req) throws Exception {
        return AccountReportService.generalLedger(request().env(), options(req));
    }

    @route(value = "/account/report/trial_balance", type = "json", methods = {"GET"})
    public Object trialBalance(AddonController.Request req) throws Exception {
        return AccountReportService.trialBalance(request().env(), options(req));
    }

    @route(value = "/account/report/balance_sheet", type = "json", methods = {"GET"})
    public Object balanceSheet(AddonController.Request req) throws Exception {
        return AccountReportService.balanceSheet(request().env(), options(req));
    }

    @route(value = "/account/report/profit_and_loss", type = "json", methods = {"GET"})
    public Object profitAndLoss(AddonController.Request req) throws Exception {
        return AccountReportService.profitAndLoss(request().env(), options(req));
    }

    @route(value = "/account/report/aged_receivable", type = "json", methods = {"GET"})
    public Object agedReceivable(AddonController.Request req) throws Exception {
        return AccountReportService.agedBalances(request().env(), true, options(req));
    }

    @route(value = "/account/report/aged_payable", type = "json", methods = {"GET"})
    public Object agedPayable(AddonController.Request req) throws Exception {
        return AccountReportService.agedBalances(request().env(), false, options(req));
    }

    @route(value = "/account/report/analytic", type = "json", methods = {"GET"})
    public Object analyticReport(AddonController.Request req) throws Exception {
        return AccountReportService.analyticReport(request().env(), options(req));
    }

    @route(value = "/account/report/drill_down/<int:line_id>", type = "json", methods = {"GET"})
    public Object drillDown(AddonController.Request req) throws Exception {
        return AccountReportService.drillDown(request().env(), pathId(req, "line_id"));
    }

    @route(value = "/account/move/<int:id>/post", type = "json", methods = {"POST"})
    public Object postMove(AddonController.Request req) throws Exception {
        return Map.of("move_ids", AccountPostingService.post(request().env(),
                List.of(pathId(req, "id"))));
    }

    @route(value = "/account/move/<int:id>/cancel", type = "json", methods = {"POST"})
    public Object cancelMove(AddonController.Request req) throws Exception {
        AccountPostingService.cancel(request().env(), List.of(pathId(req, "id")));
        return Map.of("cancelled", true);
    }

    @route(value = "/account/move/<int:id>/reverse", type = "json", methods = {"POST"})
    public Object reverseMove(AddonController.Request req) throws Exception {
        return AccountPostingService.reverse(request().env(), List.of(pathId(req, "id")),
                options(req));
    }

    @route(value = "/account/payment/<int:id>/post", type = "json", methods = {"POST"})
    public Object postPayment(AddonController.Request req) throws Exception {
        return Map.of("payment_ids", AccountPaymentService.post(request().env(),
                List.of(pathId(req, "id"))));
    }

    @route(value = "/account/payment/<int:id>/reconcile", type = "json", methods = {"POST"})
    public Object reconcilePayment(AddonController.Request req) throws Exception {
        Map<String, Object> opts = options(req);
        return AccountPaymentService.reconcileInvoices(request().env(), pathId(req, "id"),
                intList(opts.get("move_ids")), opts);
    }

    @route(value = "/account/reconcile", type = "json", methods = {"POST"})
    public Object reconcile(AddonController.Request req) throws Exception {
        Map<String, Object> opts = options(req);
        return AccountReconcileService.reconcile(request().env(),
                intList(opts.get("debit_move_ids")),
                intList(opts.get("credit_move_ids")), opts);
    }

    @route(value = "/account/reconcile/unreconcile", type = "json", methods = {"POST"})
    public Object unreconcile(AddonController.Request req) throws Exception {
        return AccountReconcileService.unreconcile(request().env(),
                intList(options(req).get("partial_ids")));
    }

    @route(value = "/account/bank/line/<int:id>/reconcile", type = "json", methods = {"POST"})
    public Object reconcileBankLine(AddonController.Request req) throws Exception {
        return AccountBankService.reconcileLine(request().env(), pathId(req, "id"),
                options(req));
    }

    @route(value = "/account/analytic/validate", type = "json", methods = {"POST"})
    public Object validateAnalytic(AddonController.Request req) throws Exception {
        Map<String, Object> opts = options(req);
        Integer company = jodoo.core.expr.Values.idsOf(
                opts.get("company_id")).stream().findFirst().orElse(null);
        AccountAnalyticService.validateDistribution(request().env(),
                company == null ? jodoo.core.res.CompanyService.currentCompany(request().env())
                        : company,
                String.valueOf(opts.get("analytic_distribution")));
        return Map.of("valid", true);
    }

    private static Map<String, Object> options(AddonController.Request req) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (req.query() != null) out.putAll(req.query());
        if (req.body() != null) out.putAll(req.body());
        return out;
    }

    private static int pathId(AddonController.Request req, String name) {
        Object raw = req.path().get(name);
        if (raw instanceof Number n) return n.intValue();
        throw new IllegalArgumentException("missing path id: " + name);
    }

    private static List<Integer> intList(Object raw) {
        List<Integer> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) out.add(n.intValue());
                else if (o != null && !String.valueOf(o).isBlank())
                    out.add(Integer.parseInt(String.valueOf(o).trim()));
            }
        }
        return out;
    }
}
