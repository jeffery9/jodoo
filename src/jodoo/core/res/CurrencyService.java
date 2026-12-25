package jodoo.core.res;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Odoo-style currency conversion over dated {@code res.currency.rate} rows.
 *
 * <p>{@code company_rate} is the value of one unit of a currency in the company currency;
 * rates are selected by effective date ({@code name <= date}) with company-specific rows
 * taking precedence over global ({@code company_id} empty/0) rows, falling back to the
 * currency's own {@code rate} field and then to {@code 1.0}. The company currency always
 * has rate {@code 1.0}. All reads go through {@link Env} so {@code AclService} implicit
 * filtering applies.</p>
 */
public final class CurrencyService {
    public static final String CURRENCY = ResDefs.RES_CURRENCY;
    public static final String RATE = ResDefs.RES_CURRENCY_RATE;
    public static final double DEFAULT_ROUNDING = 0.01;

    private static final List<String> RATE_FIELDS =
            List.of("name", "rate", "company_rate", "inverse_company_rate", "company_id");

    private CurrencyService() {}

    /** Converts using the current company, no date cutoff and target-currency rounding. */
    public static double convert(Env env, int fromId, int toId, double amount) throws Exception {
        return convert(env, fromId, toId, amount, null, null, true);
    }

    /** Odoo {@code res.currency._convert}: converts {@code amount} through the company currency. */
    public static double convert(Env env, int fromId, int toId, double amount,
                                 String date, Integer companyId, boolean round) throws Exception {
        if (!Double.isFinite(amount))
            throw new IllegalArgumentException("amount must be finite");
        LocalDate effective = date == null || date.isBlank() ? null : parseDate(date);
        int company = companyId != null ? requireId(companyId, "company_id")
                : CompanyService.currentCompany(env);
        Map<String, Object> fromRow = currencyRow(env, fromId);
        Map<String, Object> toRow = currencyRow(env, toId);
        int companyCurrency = resolveCompanyCurrency(env, company);
        double rateFrom = fromId == companyCurrency ? 1.0
                : rate(env, fromId, fromRow, effective, company);
        double rateTo = toId == companyCurrency ? 1.0
                : rate(env, toId, toRow, effective, company);
        double value = amount * rateFrom / rateTo;
        return round ? roundTo(value, roundingOf(toRow)) : value;
    }

    /** Effective company rate of one currency unit in the company currency. */
    public static double rate(Env env, int currencyId, String date, Integer companyId)
            throws Exception {
        LocalDate effective = date == null || date.isBlank() ? null : parseDate(date);
        int company = companyId != null ? requireId(companyId, "company_id")
                : CompanyService.currentCompany(env);
        return rate(env, currencyId, currencyRow(env, currencyId), effective, company);
    }

    // ---------- internals ----------

    private static double rate(Env env, int currencyId, Map<String, Object> currency,
                               LocalDate effective, int company) throws Exception {
        List<Map<String, Object>> rows = env.searchRead(RATE,
                List.of(List.of("currency_id", "=", currencyId)), RATE_FIELDS);
        List<Map<String, Object>> candidates = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Object rawDate = row.get("name");
            if (rawDate == null || String.valueOf(rawDate).isBlank()) continue;
            LocalDate rowDate = parseDate(String.valueOf(rawDate));
            if (effective != null && rowDate.isAfter(effective)) continue;
            Integer rowCompany = companyOf(row);
            if (rowCompany != null && rowCompany != 0 && rowCompany != company) continue;
            candidates.add(row);
        }
        if (candidates.isEmpty()) {
            double fallback = positive(currency.get("rate"));
            return fallback > 0 ? fallback : 1.0;
        }
        candidates.sort(Comparator
                .comparingInt((Map<String, Object> r) -> companyOf(r) != null
                        && companyOf(r) == company ? 0 : 1)
                .thenComparing((Map<String, Object> r) -> String.valueOf(r.get("name")),
                        Comparator.reverseOrder())
                .thenComparing((Map<String, Object> r) -> r.containsKey("id")
                                && r.get("id") instanceof Number n ? n.intValue() : 0,
                        Comparator.reverseOrder()));
        Map<String, Object> best = candidates.get(0);
        double companyRate = positive(best.get("company_rate"));
        double inverse = positive(best.get("inverse_company_rate"));
        double legacy = positive(best.get("rate"));
        double resolved = companyRate > 0 ? companyRate
                : inverse > 0 ? 1.0 / inverse
                : legacy;
        if (!(resolved > 0) || !Double.isFinite(resolved))
            throw new IllegalArgumentException("invalid positive rate for res.currency #"
                    + currencyId + " on " + best.get("name"));
        return resolved;
    }

    private static Map<String, Object> currencyRow(Env env, int id) throws Exception {
        int cid = requireId(id, "currency_id");
        List<Map<String, Object>> rows = env.searchRead(CURRENCY,
                List.of(List.of("id", "=", cid)),
                List.of("rate", "rounding", "decimal_places"));
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown res.currency: #" + cid);
        return rows.get(0);
    }

    private static int resolveCompanyCurrency(Env env, int company) throws Exception {
        List<Map<String, Object>> rows = env.searchRead(ResDefs.RES_COMPANY,
                List.of(List.of("id", "=", company)), List.of("currency_id"));
        if (rows.isEmpty()) return -1;
        List<Integer> ids = Values.idsOf(rows.get(0).get("currency_id"));
        return ids.isEmpty() ? -1 : ids.get(0);
    }

    private static double roundingOf(Map<String, Object> currency) {
        double rounding = positive(currency.get("rounding"));
        if (rounding > 0) return rounding;
        Object digits = currency.get("decimal_places");
        if (digits instanceof Number n && n.intValue() >= 0 && n.intValue() <= 18)
            return Math.pow(10, -n.intValue());
        return DEFAULT_ROUNDING;
    }

    private static double roundTo(double value, double quantum) {
        BigDecimal q = BigDecimal.valueOf(quantum);
        return BigDecimal.valueOf(value)
                .divide(q, 0, RoundingMode.HALF_UP)
                .multiply(q)
                .doubleValue();
    }

    private static Integer companyOf(Map<String, Object> row) {
        List<Integer> ids = Values.idsOf(row.get("company_id"));
        return ids.isEmpty() ? null : ids.get(0);
    }

    private static double positive(Object o) {
        if (!(o instanceof Number n)) return -1;
        double d = n.doubleValue();
        return Double.isFinite(d) && d > 0 ? d : -1;
    }

    private static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value.trim());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid currency rate date: " + value, e);
        }
    }

    private static int requireId(int value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be a positive id");
        return value;
    }
}
