package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;
import jodoo.core.res.CompanyService;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * Compiled Java entry point for the {@code account} addon. All accounting
 * models are declared through the JDM Record API and compiled by
 * {@code ModelClassCompiler}; shared validation helpers live here.
 */
public final class AccountModels implements AddonCode {
    @Override
    public String addon() { return "account"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return classes();
    }

    public static List<Class<? extends Record<?>>> classes() {
        return List.of(
                AccountGroup.class, AccountAccount.class, AccountJournal.class,
                AccountTax.class, AccountFiscalPosition.class, AccountFiscalPositionTax.class,
                AccountPaymentTerm.class, AccountPaymentTermLine.class, AccountLockDate.class,
                AccountMove.class, AccountMoveLine.class, AccountPaymentMethod.class,
                AccountPayment.class, AccountBankStatement.class, AccountBankStatementLine.class,
                AccountPartialReconcile.class, AccountFullReconcile.class,
                AccountAnalyticPlan.class, AccountAnalyticAccount.class, AccountAnalyticLine.class,
                AccountAuditLog.class);
    }

    public static String trimmed(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    public static String requiredText(Object raw, String label) {
        String value = trimmed(raw);
        if (value.isEmpty()) throw new IllegalArgumentException(label + " is required");
        return value;
    }

    public static double num(Object raw, String label) {
        if (raw == null) return 0.0d;
        double value = Values.num(raw);
        if (!Double.isFinite(value))
            throw new IllegalArgumentException(label + " must be finite");
        return value;
    }

    public static double roundMoney(Object raw) {
        return DecimalMath.round(num(raw, "amount"), 2);
    }

    public static int relationId(Object raw, String label) {
        if (raw == null) throw new IllegalArgumentException(label + " is required");
        int id = (int) Values.num(raw);
        if (id <= 0) throw new IllegalArgumentException(label + " must be a positive id");
        return id;
    }

    public static Integer optionalRelation(Object raw) {
        if (raw == null || "".equals(String.valueOf(raw).trim())) return null;
        int id = (int) Values.num(raw);
        return id > 0 ? id : null;
    }

    public static String requiredDate(Object raw, String label) {
        String value = trimmed(raw);
        if (value.isEmpty()) throw new IllegalArgumentException(label + " is required");
        try {
            LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(label + " must be an ISO date");
        }
        return value;
    }

    public static String optionalDate(Object raw, String label) {
        String value = trimmed(raw);
        if (value.isEmpty()) return null;
        try {
            LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(label + " must be an ISO date");
        }
        return value;
    }

    public static Map<String, Object> copy(Map<String, Object> vals) {
        return new LinkedHashMap<>(vals == null ? Map.of() : vals);
    }

    public static int companyOf(Env env, Integer companyId) throws Exception {
        if (companyId != null && companyId > 0) return companyId;
        return CompanyService.currentCompany(env);
    }

    public static Integer asId(Object raw) {
        List<Integer> ids = Values.idsOf(raw);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public static String asText(Object raw) {
        return raw == null ? "" : String.valueOf(raw);
    }

    public static boolean asBool(Object raw) {
        if (raw instanceof Boolean b) return b;
        return "true".equalsIgnoreCase(asText(raw)) || "1".equals(asText(raw));
    }

    public static double asNum(Object raw) {
        return num(raw, "amount");
    }

    public static Map<String, Object> row(Env env, String model, int id, List<String> fields) {
        List<Map<String, Object>> rows = env.read(model, List.of(id), fields);
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    public static String entryName(Env env, int journalId) throws Exception {
        Map<String, Object> journal = row(env, "account.journal", journalId,
                List.of("sequence_prefix", "sequence_next", "code"));
        int next = (int) Math.max(1, Values.num(journal.get("sequence_next")));
        String prefix = asText(journal.get("sequence_prefix"));
        if (prefix.isBlank()) prefix = asText(journal.get("code"));
        if (prefix.isBlank()) prefix = "ACC";
        env.write("account.journal", List.of(journalId), Map.of("sequence_next", next + 1));
        return prefix + String.format("%06d", next);
    }
}
