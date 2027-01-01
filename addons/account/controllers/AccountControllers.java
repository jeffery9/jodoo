package jodoo.addons.account.controllers;

import jodoo.addons.account.models.AccountAnalyticService;
import jodoo.addons.account.models.AccountBankService;
import jodoo.addons.account.models.AccountPaymentService;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.addons.account.models.AccountReconcileService;
import jodoo.addons.account.models.AccountReportService;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** HTTP controller routes for the {@code account} addon. */
public final class AccountControllers implements AddonCode {
    @Override
    public String addon() { return "account"; }

    @Override
    public List<AddonController> controllers() {
        return List.of(
                AddonController.code("account", "/account/ping", List.of("GET"),
                        "none", "json", null, (env, req) ->
                                Map.of("status", "ok", "addon", "account", "engine", "java")),
                AddonController.code("account", "/account/report/general_ledger", List.of("GET"),
                        "user", "json", null, (env, req) ->
                                AccountReportService.generalLedger(env, options(req))),
                AddonController.code("account", "/account/report/trial_balance", List.of("GET"),
                        "user", "json", null, (env, req) ->
                                AccountReportService.trialBalance(env, options(req))),
                AddonController.code("account", "/account/report/balance_sheet", List.of("GET"),
                        "user", "json", null, (env, req) ->
                                AccountReportService.balanceSheet(env, options(req))),
                AddonController.code("account", "/account/report/profit_and_loss", List.of("GET"),
                        "user", "json", null, (env, req) ->
                                AccountReportService.profitAndLoss(env, options(req))),
                AddonController.code("account", "/account/report/aged_receivable", List.of("GET"),
                        "user", "json", null, (env, req) ->
                                AccountReportService.agedBalances(env, true, options(req))),
                AddonController.code("account", "/account/report/aged_payable", List.of("GET"),
                        "user", "json", null, (env, req) ->
                                AccountReportService.agedBalances(env, false, options(req))),
                AddonController.code("account", "/account/report/analytic", List.of("GET"),
                        "user", "json", null, (env, req) ->
                                AccountReportService.analyticReport(env, options(req))),
                AddonController.code("account", "/account/report/drill_down/<int:line_id>",
                        List.of("GET"), "user", "json", null, (env, req) ->
                                AccountReportService.drillDown(env, pathId(req, "line_id"))),
                AddonController.code("account", "/account/move/<int:id>/post", List.of("POST"),
                        "user", "json", null, (env, req) ->
                                Map.of("move_ids", AccountPostingService.post(env,
                                        List.of(pathId(req, "id"))))),
                AddonController.code("account", "/account/move/<int:id>/cancel", List.of("POST"),
                        "user", "json", null, (env, req) -> {
                            AccountPostingService.cancel(env, List.of(pathId(req, "id")));
                            return Map.of("cancelled", true);
                        }),
                AddonController.code("account", "/account/move/<int:id>/reverse", List.of("POST"),
                        "user", "json", null, (env, req) ->
                                AccountPostingService.reverse(env, List.of(pathId(req, "id")),
                                        options(req))),
                AddonController.code("account", "/account/payment/<int:id>/post", List.of("POST"),
                        "user", "json", null, (env, req) ->
                                Map.of("payment_ids", AccountPaymentService.post(env,
                                        List.of(pathId(req, "id"))))),
                AddonController.code("account", "/account/payment/<int:id>/reconcile",
                        List.of("POST"), "user", "json", null, (env, req) ->
                                AccountPaymentService.reconcileInvoices(env, pathId(req, "id"),
                                        intList(options(req).get("move_ids")), options(req))),
                AddonController.code("account", "/account/reconcile", List.of("POST"),
                        "user", "json", null, (env, req) -> {
                            Map<String, Object> opts = options(req);
                            return AccountReconcileService.reconcile(env,
                                    intList(opts.get("debit_move_ids")),
                                    intList(opts.get("credit_move_ids")), opts);
                        }),
                AddonController.code("account", "/account/reconcile/unreconcile",
                        List.of("POST"), "user", "json", null, (env, req) ->
                                AccountReconcileService.unreconcile(env,
                                        intList(options(req).get("partial_ids")))),
                AddonController.code("account", "/account/bank/line/<int:id>/reconcile",
                        List.of("POST"), "user", "json", null, (env, req) ->
                                AccountBankService.reconcileLine(env, pathId(req, "id"),
                                        options(req))),
                AddonController.code("account", "/account/analytic/validate", List.of("POST"),
                        "user", "json", null, (env, req) -> {
                            Map<String, Object> opts = options(req);
                            Integer company = jodoo.core.expr.Values.idsOf(
                                    opts.get("company_id")).stream().findFirst().orElse(null);
                            AccountAnalyticService.validateDistribution(env,
                                    company == null ? jodoo.core.res.CompanyService.currentCompany(env)
                                            : company,
                                    String.valueOf(opts.get("analytic_distribution")));
                            return Map.of("valid", true);
                        }));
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
