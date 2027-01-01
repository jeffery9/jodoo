package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tax computation and fiscal-position mapping (AC-012, AC-013). */
public final class AccountTaxService {
    private AccountTaxService() {}

    public static final List<String> TAX_FIELDS = List.of(
            "name", "amount", "amount_type", "type_tax_use", "price_include",
            "account_id", "company_id", "active");

    /** Returns the tax amount for a base amount using exact decimal arithmetic. */
    public static double compute(Env env, int taxId, double base) throws Exception {
        Map<String, Object> tax = AccountModels.row(env, "account.tax", taxId, TAX_FIELDS);
        if (tax.isEmpty()) throw new IllegalArgumentException("unknown account.tax #" + taxId);
        if (!AccountModels.asBool(tax.get("active")))
            throw new IllegalArgumentException("inactive tax #" + taxId);
        double amount = AccountModels.asNum(tax.get("amount"));
        String type = AccountModels.asText(tax.get("amount_type"));
        boolean include = AccountModels.asBool(tax.get("price_include"));
        double taxValue = "fixed".equals(type)
                ? amount
                : DecimalMath.multiply(base, DecimalMath.divide(amount, 100.0d, 12));
        if (include) {
            double net = DecimalMath.subtract(base, taxValue);
            return DecimalMath.round(net, 2);
        }
        return DecimalMath.round(taxValue, 2);
    }

    /** Computes untaxed net and tax amount for a tax-inclusive line. */
    public static Map<String, Double> splitInclusive(Env env, int taxId, double gross)
            throws Exception {
        double tax = compute(env, taxId, gross);
        double net = DecimalMath.round(DecimalMath.subtract(gross, tax), 2);
        Map<String, Double> out = new LinkedHashMap<>();
        out.put("net", net);
        out.put("tax", tax);
        return out;
    }

    /** Maps a source tax through an active fiscal position, when a mapping exists. */
    public static Integer mapTax(Env env, Integer positionId, Integer taxId) throws Exception {
        if (positionId == null || taxId == null) return taxId;
        List<Map<String, Object>> rows = env.searchRead("account.fiscal.position.tax",
                List.of(List.of("position_id", "=", positionId)),
                List.of("tax_src_id", "tax_dest_id"));
        for (Map<String, Object> row : rows) {
            Integer src = AccountModels.asId(row.get("tax_src_id"));
            Integer dst = AccountModels.asId(row.get("tax_dest_id"));
            if (src != null && src.equals(taxId)) return dst == null ? taxId : dst;
        }
        return taxId;
    }

    /** Maps a source account through an active fiscal position, when a mapping exists. */
    public static Integer mapAccount(Env env, Integer positionId, Integer accountId)
            throws Exception {
        if (positionId == null || accountId == null) return accountId;
        List<Map<String, Object>> rows = env.searchRead("account.fiscal.position.tax",
                List.of(List.of("position_id", "=", positionId)),
                List.of("account_src_id", "account_dest_id"));
        for (Map<String, Object> row : rows) {
            Integer src = AccountModels.asId(row.get("account_src_id"));
            Integer dst = AccountModels.asId(row.get("account_dest_id"));
            if (src != null && src.equals(accountId)) return dst == null ? accountId : dst;
        }
        return accountId;
    }

    /** Returns the configured tax account for a tax, if any. */
    public static Integer taxAccount(Env env, int taxId) throws Exception {
        Map<String, Object> tax = AccountModels.row(env, "account.tax", taxId, TAX_FIELDS);
        return AccountModels.asId(tax.get("account_id"));
    }
}
