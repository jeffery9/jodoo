package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.res.CurrencyService;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Invoice and credit-note builder: turns business lines into balanced
 * accounting entries with revenue/expense, taxes, payment-term due dates
 * and analytic distribution (INV-001..INV-009, AC-012, AC-013, ANA-005).
 */
public final class AccountInvoiceService {
    private AccountInvoiceService() {}

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE;

    /** Creates a draft customer invoice, vendor bill or credit note. */
    public static int createInvoice(Env env, Map<String, Object> vals,
                                    List<Map<String, Object>> lines) throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            Map<String, Object> move = new LinkedHashMap<>(vals);
            String moveType = AccountModels.asText(move.getOrDefault("move_type", "out_invoice"));
            if (!AccountMove.MOVE_TYPES.contains(moveType))
                throw new IllegalArgumentException("invalid move_type: " + moveType);
            if ("entry".equals(moveType))
                throw new IllegalArgumentException("use AccountPostingService for manual entries");
            int journalId = AccountModels.relationId(move.get("journal_id"), "journal_id");
            Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                    List.of("company_id", "currency_id", "active"));
            if (journal.isEmpty() || !AccountModels.asBool(journal.get("active")))
                throw new IllegalArgumentException("unknown or inactive journal #" + journalId);
            int company = AccountModels.companyOf(env, AccountModels.asId(move.get("company_id")));
            Integer journalCompany = AccountModels.asId(journal.get("company_id"));
            if (journalCompany != null && journalCompany != company)
                throw new IllegalArgumentException("invoice journal company differs from move company");
            int companyCurrency = AccountPostingService.companyCurrency(env, company);
            int currency = AccountModels.asId(move.get("currency_id")) != null
                    ? AccountModels.asId(move.get("currency_id"))
                    : AccountModels.asId(journal.get("currency_id")) != null
                    ? AccountModels.asId(journal.get("currency_id"))
                    : companyCurrency;
            String date = AccountModels.requiredDate(
                    move.get("date") == null ? move.get("invoice_date") : move.get("date"),
                    "invoice date");
            Integer fiscalPosition = AccountModels.asId(move.get("fiscal_position_id"));
            boolean customerFacing = "out_invoice".equals(moveType) || "out_refund".equals(moveType);
            boolean arDebit = "out_invoice".equals(moveType) || "in_refund".equals(moveType);
            int sign = arDebit ? 1 : -1;
            // Expense lines are positive on bills, income lines negative on invoices.
            int baseSign = "out_invoice".equals(moveType) || "in_refund".equals(moveType) ? -1 : 1;

            List<Map<String, Object>> accountingLines = new ArrayList<>();
            double netCurrency = 0.0d;
            double netCompany = 0.0d;
            double taxCurrency = 0.0d;
            double taxCompany = 0.0d;
            if (lines == null || lines.isEmpty())
                throw new IllegalArgumentException("invoice requires at least one line");
            for (Map<String, Object> raw : lines) {
                int baseAccount = AccountModels.relationId(raw.get("account_id"), "line account_id");
                Integer mappedAccount = AccountTaxService.mapAccount(env, fiscalPosition, baseAccount);
                double quantity = raw.get("quantity") == null ? 1.0d
                        : AccountModels.num(raw.get("quantity"), "quantity");
                double price = raw.get("price_unit") == null ? 0.0d
                        : AccountModels.num(raw.get("price_unit"), "price_unit");
                double amountCurrency = raw.get("amount") != null
                        ? AccountModels.roundMoney(raw.get("amount"))
                        : AccountModels.roundMoney(DecimalMath.multiply(quantity, price));
                List<Integer> taxIds = taxIds(raw.get("tax_ids"));
                boolean priceInclude = AccountModels.asBool(raw.get("price_include"));
                double lineNetCurrency = amountCurrency;
                double lineTaxCurrency = 0.0d;
                Map<Integer, Double> taxByAccount = new LinkedHashMap<>();
                Map<Integer, Integer> taxOfAccount = new LinkedHashMap<>();
                for (Integer taxId : taxIds) {
                    Integer mappedTax = AccountTaxService.mapTax(env, fiscalPosition, taxId);
                    double taxValue;
                    if (priceInclude) {
                        Map<String, Double> split = AccountTaxService.splitInclusive(env, mappedTax,
                                amountCurrency);
                        lineNetCurrency = DecimalMath.round(lineNetCurrency - split.get("tax"), 2);
                        taxValue = split.get("tax");
                    } else {
                        taxValue = AccountTaxService.compute(env, mappedTax, amountCurrency);
                    }
                    lineTaxCurrency = DecimalMath.add(lineTaxCurrency, taxValue);
                    Integer taxAccount = AccountTaxService.taxAccount(env, mappedTax);
                    if (taxAccount == null)
                        throw new IllegalArgumentException("tax #" + mappedTax + " has no tax account");
                    Integer mappedTaxAccount = AccountTaxService.mapAccount(env, fiscalPosition, taxAccount);
                    taxByAccount.put(mappedTaxAccount,
                            DecimalMath.add(taxByAccount.getOrDefault(mappedTaxAccount, 0.0d), taxValue));
                    taxOfAccount.put(mappedTaxAccount, mappedTax);
                }
                double lineNetCompany = CurrencyService.convert(env, currency, companyCurrency,
                        lineNetCurrency, date, company, true);
                Map<String, Object> baseLine = line(raw, mappedAccount,
                        DecimalMath.multiply(lineNetCompany, baseSign),
                        DecimalMath.multiply(lineNetCurrency, baseSign), date, company);
                baseLine.put("tax_ids", taxIds);
                accountingLines.add(baseLine);
                netCurrency = DecimalMath.add(netCurrency, lineNetCurrency);
                netCompany = DecimalMath.add(netCompany, lineNetCompany);
                for (Map.Entry<Integer, Double> t : taxByAccount.entrySet()) {
                    double tc = CurrencyService.convert(env, currency, companyCurrency,
                            t.getValue(), date, company, true);
                    Map<String, Object> taxLine = line(raw, t.getKey(),
                            DecimalMath.multiply(tc, baseSign),
                            DecimalMath.multiply(t.getValue(), baseSign), date, company);
                    taxLine.put("tax_base_amount", DecimalMath.round(lineNetCompany, 2));
                    taxLine.put("tax_line_id", taxOfAccount.get(t.getKey()));
                    accountingLines.add(taxLine);
                    taxCurrency = DecimalMath.add(taxCurrency, t.getValue());
                    taxCompany = DecimalMath.add(taxCompany, tc);
                }
            }
            double totalCurrency = DecimalMath.round(DecimalMath.add(netCurrency, taxCurrency), 2);
            double totalCompany = DecimalMath.round(DecimalMath.add(netCompany, taxCompany), 2);
            int receivableAccount = resolvePartnerAccount(env, company, customerFacing);
            List<double[]> installments = installments(env, move, totalCurrency, totalCompany, date);
            List<String> maturities = maturityDates(env, move, date, installments.size());
            for (int i = 0; i < installments.size(); i++) {
                double[] part = installments.get(i);
                Map<String, Object> ar = new LinkedHashMap<>();
                ar.put("account_id", receivableAccount);
                ar.put("partner_id", move.get("partner_id"));
                ar.put("name", "Invoice settlement");
                ar.put("date", date);
                ar.put("date_maturity", maturities.get(i));
                ar.put("balance", DecimalMath.multiply(AccountModels.roundMoney(part[1]), sign));
                ar.put("amount_currency", DecimalMath.multiply(AccountModels.roundMoney(part[0]), sign));
                accountingLines.add(ar);
            }
            move.put("company_id", company);
            move.put("currency_id", currency);
            move.put("company_currency_id", companyCurrency);
            move.put("date", date);
            move.put("invoice_date", date);
            move.put("invoice_date_due", maturities.isEmpty() ? date : maturities.get(maturities.size() - 1));
            move.put("amount_untaxed", AccountModels.roundMoney(netCompany));
            move.put("amount_tax", AccountModels.roundMoney(taxCompany));
            move.put("amount_total", totalCompany);
            move.put("amount_residual", totalCompany);
            move.put("state", "draft");
            move.put("payment_state", "not_paid");
            move.put("amount_paid", 0.0d);
            move.put("name", move.get("name") == null ? "" : move.get("name"));
            return AccountPostingService.createMove(env, move, accountingLines);
        });
    }

    /** Creates an invoice from a business order with source traceability. */
    public static int createFromOrder(Env env, String sourceModel, int sourceId,
                                      Map<String, Object> vals,
                                      List<Map<String, Object>> orderLines) throws Exception {
        Map<String, Object> move = new LinkedHashMap<>(vals);
        move.put("source_model", sourceModel);
        move.put("source_id", sourceId);
        if (move.get("origin") == null) move.put("origin", sourceModel + "#" + sourceId);
        int invoiceId = createInvoice(env, move, orderLines);
        for (Map<String, Object> line : AccountPostingService.moveLines(env, invoiceId)) {
            env.write("account.move.line", List.of(((Number) line.get("id")).intValue()),
                    Map.of("source_model", sourceModel, "source_id", sourceId));
        }
        return invoiceId;
    }

    /** Creates a linked credit note reversing a posted invoice or bill (INV-007). */
    public static int createCreditNote(Env env, int invoiceId, Map<String, Object> kw)
            throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            Map<String, Object> original = AccountModels.row(env, "account.move", invoiceId,
                    AccountPostingService.MOVE_FIELDS);
            if (original.isEmpty()) throw new IllegalArgumentException("unknown invoice #" + invoiceId);
            String type = AccountModels.asText(original.get("move_type"));
            if ("entry".equals(type)) throw new IllegalArgumentException("not an invoice");
            String refundType = "out_invoice".equals(type) ? "out_refund"
                    : "in_invoice".equals(type) ? "in_refund" : type;
            String date = kw != null && kw.get("date") != null
                    ? AccountModels.requiredDate(kw.get("date"), "credit note date")
                    : AccountModels.asText(original.get("date"));
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("journal_id", original.get("journal_id"));
            vals.put("company_id", original.get("company_id"));
            vals.put("currency_id", original.get("currency_id"));
            vals.put("date", date);
            vals.put("invoice_date", date);
            vals.put("move_type", refundType);
            vals.put("partner_id", original.get("partner_id"));
            vals.put("origin", AccountModels.asText(original.get("name")));
            vals.put("ref", "Credit note for " + AccountModels.asText(original.get("name")));
            vals.put("amount_untaxed", original.get("amount_untaxed"));
            vals.put("amount_tax", original.get("amount_tax"));
            vals.put("amount_total", original.get("amount_total"));
            vals.put("amount_residual", original.get("amount_total"));
            vals.put("source_model", "account.move");
            vals.put("source_id", invoiceId);
            List<Map<String, Object>> lines = new ArrayList<>();
            for (Map<String, Object> line : AccountPostingService.moveLines(env, invoiceId)) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("account_id", line.get("account_id"));
                r.put("partner_id", line.get("partner_id"));
                r.put("name", line.get("name"));
                r.put("date", date);
                r.put("date_maturity", date);
                r.put("debit", line.get("credit"));
                r.put("credit", line.get("debit"));
                r.put("amount_currency", AccountModels.roundMoney(
                        -AccountModels.asNum(line.get("amount_currency"))));
                r.put("tax_ids", line.get("tax_ids"));
                r.put("tax_line_id", line.get("tax_line_id"));
                r.put("analytic_distribution", line.get("analytic_distribution"));
                lines.add(r);
            }
            return AccountPostingService.createMove(env, vals, lines);
        });
    }

    private static Map<String, Object> line(Map<String, Object> raw, int accountId,
                                            double balance, double amountCurrency,
                                            String date, int company) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("account_id", accountId);
        line.put("name", raw.get("name") == null ? "" : raw.get("name"));
        line.put("date", date);
        line.put("date_maturity", raw.getOrDefault("date_maturity", date));
        line.put("balance", AccountModels.roundMoney(balance));
        line.put("amount_currency", AccountModels.roundMoney(amountCurrency));
        line.put("company_id", company);
        line.put("analytic_distribution", raw.get("analytic_distribution"));
        return line;
    }

    private static List<Integer> taxIds(Object raw) {
        List<Integer> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                Integer id = AccountModels.asId(o);
                if (id != null && id > 0) out.add(id);
            }
        } else {
            Integer id = AccountModels.asId(raw);
            if (id != null && id > 0) out.add(id);
        }
        return out;
    }

    private static int resolvePartnerAccount(Env env, int company, boolean customerFacing)
            throws Exception {
        String wanted = customerFacing ? "asset_receivable" : "liability_payable";
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "account_type", "reconcile", "active"));
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if (wanted.equals(a.get("account_type")) && AccountModels.asBool(a.get("reconcile")))
                return ((Number) a.get("id")).intValue();
        }
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if (wanted.equals(a.get("account_type")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("no " + wanted + " account configured for company #" + company);
    }

    private static List<double[]> installments(Env env, Map<String, Object> move,
                                               double totalCurrency, double totalCompany,
                                               String date) throws Exception {
        Integer termId = AccountModels.asId(move.get("invoice_payment_term_id"));
        if (termId == null) return List.of(new double[]{totalCurrency, totalCompany});
        List<Map<String, Object>> rows = env.searchRead("account.payment.term.line",
                List.of(List.of("term_id", "=", termId)),
                List.of("value", "value_amount", "days", "option", "sequence"));
        rows.sort((a, b) -> Integer.compare(
                (int) AccountModels.asNum(a.get("sequence")),
                (int) AccountModels.asNum(b.get("sequence"))));
        if (rows.isEmpty()) return List.of(new double[]{totalCurrency, totalCompany});
        double percent = 0.0d;
        for (Map<String, Object> r : rows) percent = DecimalMath.add(percent,
                AccountModels.asNum(r.get("value")));
        if (!DecimalMath.equals(percent, 100.0d))
            throw new IllegalArgumentException("payment term installments must sum to 100");
        List<double[]> out = new ArrayList<>();
        double allocatedCurrency = 0.0d;
        double allocatedCompany = 0.0d;
        for (int i = 0; i < rows.size(); i++) {
            double pct = AccountModels.asNum(rows.get(i).get("value"));
            double partCurrency = i == rows.size() - 1
                    ? DecimalMath.round(DecimalMath.subtract(totalCurrency, allocatedCurrency), 2)
                    : DecimalMath.round(DecimalMath.divide(
                            DecimalMath.multiply(totalCurrency, pct), 100.0d, 12), 2);
            double partCompany = i == rows.size() - 1
                    ? DecimalMath.round(DecimalMath.subtract(totalCompany, allocatedCompany), 2)
                    : DecimalMath.round(DecimalMath.divide(
                            DecimalMath.multiply(totalCompany, pct), 100.0d, 12), 2);
            allocatedCurrency = DecimalMath.add(allocatedCurrency, partCurrency);
            allocatedCompany = DecimalMath.add(allocatedCompany, partCompany);
            out.add(new double[]{partCurrency, partCompany});
        }
        return out;
    }

    private static List<String> maturityDates(Env env, Map<String, Object> move, String date,
                                              int count) throws Exception {
        if (count <= 1 && move.get("invoice_date_due") != null)
            return List.of(AccountModels.requiredDate(move.get("invoice_date_due"), "due date"));
        Integer termId = AccountModels.asId(move.get("invoice_payment_term_id"));
        if (termId == null) return List.of(date);
        List<Map<String, Object>> rows = env.searchRead("account.payment.term.line",
                List.of(List.of("term_id", "=", termId)),
                List.of("days", "option", "sequence"));
        rows.sort((a, b) -> Integer.compare(
                (int) AccountModels.asNum(a.get("sequence")),
                (int) AccountModels.asNum(b.get("sequence"))));
        LocalDate base = LocalDate.parse(date);
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            int days = (int) AccountModels.asNum(r.get("days"));
            LocalDate start = "day_after_end_of_month".equals(r.get("option"))
                    ? YearMonth.from(base).atEndOfMonth() : base;
            out.add(start.plusDays(days).format(ISO));
        }
        return out;
    }

    /** Creates and posts a customer down payment invoice for a business order. */
    public static int createDownPayment(Env env, String sourceModel, int sourceId,
                                        Map<String, Object> vals, double amount) throws Exception {
        amount = AccountModels.roundMoney(amount);
        if (DecimalMath.compare(amount, 0.0d) <= 0)
            throw new IllegalArgumentException("down payment amount must be positive");
        Map<String, Object> v = vals == null ? Map.of() : vals;
        int journalId = AccountModels.relationId(v.get("journal_id"), "down payment journal_id");
        Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                List.of("company_id", "currency_id", "active"));
        if (journal.isEmpty() || !AccountModels.asBool(journal.get("active")))
            throw new IllegalArgumentException("unknown or inactive down payment journal #" + journalId);
        int company = AccountModels.companyOf(env, AccountModels.asId(v.get("company_id")));
        Integer journalCompany = AccountModels.asId(journal.get("company_id"));
        if (journalCompany != null && journalCompany != company)
            throw new IllegalArgumentException("down payment journal company differs from move company");
        int companyCurrency = AccountPostingService.companyCurrency(env, company);
        int currency = AccountModels.asId(v.get("currency_id")) != null
                ? AccountModels.asId(v.get("currency_id"))
                : AccountModels.asId(journal.get("currency_id")) != null
                ? AccountModels.asId(journal.get("currency_id")) : companyCurrency;
        String date = AccountModels.requiredDate(v.get("date"), "down payment date");
        double companyAmount = CurrencyService.convert(env, currency, companyCurrency,
                amount, date, company, true);
        int receivable = resolvePartnerAccount(env, company, true);
        int downPaymentAccount = resolveDownPaymentAccount(env, company);
        Map<String, Object> move = new LinkedHashMap<>();
        move.put("journal_id", journalId);
        move.put("company_id", company);
        move.put("currency_id", currency);
        move.put("company_currency_id", companyCurrency);
        move.put("date", date);
        move.put("invoice_date", date);
        move.put("invoice_date_due", date);
        move.put("move_type", "out_invoice");
        move.put("is_down_payment", true);
        move.put("partner_id", v.get("partner_id"));
        move.put("ref", v.get("ref"));
        move.put("origin", v.get("origin"));
        move.put("source_model", sourceModel);
        move.put("source_id", sourceId);
        move.put("amount_untaxed", companyAmount);
        move.put("amount_tax", 0.0d);
        move.put("amount_total", companyAmount);
        move.put("amount_residual", companyAmount);
        move.put("amount_paid", 0.0d);
        move.put("payment_state", "not_paid");
        move.put("state", "draft");
        move.put("name", "");
        Map<String, Object> debit = new LinkedHashMap<>();
        debit.put("account_id", receivable);
        debit.put("partner_id", v.get("partner_id"));
        debit.put("name", "Customer down payment");
        debit.put("date", date);
        debit.put("date_maturity", date);
        debit.put("balance", companyAmount);
        debit.put("amount_currency", amount);
        Map<String, Object> credit = new LinkedHashMap<>();
        credit.put("account_id", downPaymentAccount);
        credit.put("partner_id", v.get("partner_id"));
        credit.put("name", "Customer down payment");
        credit.put("date", date);
        credit.put("date_maturity", date);
        credit.put("balance", DecimalMath.round(-companyAmount, 2));
        credit.put("amount_currency", DecimalMath.round(-amount, 2));
        int id = AccountPostingService.createMove(env, move, List.of(debit, credit));
        AccountPostingService.post(env, List.of(id));
        return id;
    }

    /** Returns the posted down payment total and credit account for one business order. */
    public static Map<String, Object> downPaymentTotals(Env env, String sourceModel, int sourceId)
            throws Exception {
        List<Map<String, Object>> moves = env.searchRead("account.move", List.of(
                List.of("source_model", "=", sourceModel),
                List.of("source_id", "=", sourceId),
                List.of("is_down_payment", "=", true),
                List.of("state", "=", "posted"),
                List.of("move_type", "=", "out_invoice")),
                List.of("id", "amount_total"));
        double total = 0.0d;
        Integer account = null;
        for (Map<String, Object> m : moves) {
            total = DecimalMath.add(total, AccountModels.asNum(m.get("amount_total")));
            if (account == null) {
                for (Map<String, Object> l : AccountPostingService.moveLines(env,
                        ((Number) m.get("id")).intValue())) {
                    if (AccountModels.asNum(l.get("credit")) > 0) {
                        account = AccountModels.asId(l.get("account_id"));
                        break;
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("amount", AccountModels.roundMoney(total));
        out.put("account_id", account);
        return out;
    }

    private static int resolveDownPaymentAccount(Env env, int company) throws Exception {
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "account_type", "name", "reconcile", "active"));
        for (String hint : List.of("customer down payment", "down payment", "customer prepayment")) {
            for (Map<String, Object> a : accounts) {
                Integer c = AccountModels.asId(a.get("company_id"));
                if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
                if (AccountModels.asText(a.get("name")).toLowerCase().contains(hint)
                        && AccountModels.asBool(a.get("reconcile")))
                    return ((Number) a.get("id")).intValue();
            }
        }
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if ("liability_current".equals(a.get("account_type"))
                    && AccountModels.asBool(a.get("reconcile")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("no customer down payment account configured for company #" + company);
    }
}
