package jodoo.addons.account.models;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.res.CompanyService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared lookup helpers for business documents that integrate with {@code account}.
 * Lives in {@code account} so {@code sale} and {@code purchase} share the same
 * journal and chart-of-account resolution without depending on each other.
 */
public final class AccountBridgeSupport {
    private AccountBridgeSupport() {}

    public static Map<String, Object> row(Env env, String model, int id, List<String> fields) {
        List<Map<String, Object>> rows = env.read(model, List.of(id), fields);
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    public static Integer asId(Object raw) {
        List<Integer> ids = Values.idsOf(raw);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public static String asText(Object raw) {
        return raw == null ? "" : String.valueOf(raw);
    }

    public static int companyOf(Env env, Integer company) throws Exception {
        return company != null && company > 0 ? company : CompanyService.currentCompany(env);
    }

    public static Map<String, Object> findJournal(Env env, String type, int company)
            throws Exception {
        List<Map<String, Object>> journals = env.searchRead("account.journal", List.of(),
                List.of("id", "company_id", "type", "active"));
        for (Map<String, Object> j : journals) {
            Integer c = asId(j.get("company_id"));
            if (c != null && c != company) continue;
            if (type.equals(j.get("type")) && !Boolean.FALSE.equals(j.get("active"))) return j;
        }
        throw new IllegalArgumentException("no " + type + " journal for company #" + company);
    }

    public static int findAccountByCode(Env env, int company, String code) throws Exception {
        if (code == null || code.isBlank())
            throw new IllegalArgumentException("line account_id or account_code is required");
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "code", "active"));
        for (Map<String, Object> a : accounts) {
            Integer c = asId(a.get("company_id"));
            if (c != null && c != company) continue;
            if (code.equals(a.get("code")) && !Boolean.FALSE.equals(a.get("active")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("unknown account code " + code + " in company #" + company);
    }

    /**
     * Settles open payments sourced from one business order against its posted
     * invoices or bills. Returns the reconciled payment and partial ids.
     */
    public static Map<String, Object> reconcileOrderPayments(
            Env env, String model, int orderId, Map<String, Object> options) throws Exception {
        List<Map<String, Object>> payments = env.searchRead("account.payment", List.of(
                List.of("source_model", "=", model),
                List.of("source_id", "=", orderId),
                List.of("state", "=", "posted")),
                List.of("id", "residual"));
        List<Integer> paymentIds = new ArrayList<>();
        List<Integer> moveIds = new ArrayList<>();
        for (Map<String, Object> p : payments) {
            if (AccountModels.asNum(p.get("residual")) <= 0.005d) continue;
            paymentIds.add(((Number) p.get("id")).intValue());
        }
        if (paymentIds.isEmpty())
            throw new IllegalArgumentException("no open payment for " + model + " #" + orderId);
        List<Map<String, Object>> moves = env.searchRead("account.move", List.of(
                List.of("source_model", "=", model),
                List.of("source_id", "=", orderId),
                List.of("state", "=", "posted")),
                List.of("id", "amount_residual"));
        for (Map<String, Object> m : moves) {
            if (AccountModels.asNum(m.get("amount_residual")) > 0.005d)
                moveIds.add(((Number) m.get("id")).intValue());
        }
        if (moveIds.isEmpty())
            throw new IllegalArgumentException("no open invoice or bill for " + model + " #" + orderId);
        Map<String, Object> kw = options == null ? new LinkedHashMap<>() : new LinkedHashMap<>(options);
        kw.putIfAbsent("date", java.time.LocalDate.now().toString());
        List<Integer> partialIds = new ArrayList<>();
        for (int pid : paymentIds) {
            Map<String, Object> result = AccountPaymentService.reconcileInvoices(env, pid, moveIds, kw);
            Object partials = result.get("partial_ids");
            if (partials instanceof List<?> list) {
                for (Object o : list) if (o instanceof Number n) partialIds.add(n.intValue());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payment_ids", paymentIds);
        out.put("move_ids", moveIds);
        out.put("partial_ids", partialIds);
        return out;
    }
}
