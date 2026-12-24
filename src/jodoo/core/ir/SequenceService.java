package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.res.CompanyService;
import jodoo.core.store.Store;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Odoo {@code ir.sequence} formal numbering: prefix/suffix with date placeholders,
 * zero padding, increments, date-range rollover and company/code scoping.
 * Allocation uses {@link Store#nextSequence} on an atomic, non-transactional
 * counter (PostgreSQL upsert for {@code JdbcStore}, {@code AtomicLong} for
 * {@code MemoryStore}), so independent processes never hand out the same number
 * and rolled-back work leaves a gap like PostgreSQL sequences.
 */
public final class SequenceService {
    public static final String MODEL = "ir.sequence";
    public static final String DATE_RANGE = "ir.sequence.date_range";
    private static final Pattern PLACEHOLDER = Pattern.compile("%\\(([a-zA-Z0-9_]+)\\)s");

    private SequenceService() {}

    /** Validates padding, increment and prefix/suffix date placeholders. */
    public static void validate(Map<String, Object> row) {
        int padding = integer(row.get("padding"), 0);
        if (padding < 0 || padding > 18)
            throw new IllegalArgumentException("ir.sequence padding must be 0..18: " + padding);
        if (integer(row.get("number_increment"), 1) < 1)
            throw new IllegalArgumentException("ir.sequence number_increment must be >= 1");
        if (integer(row.get("number_next_actual"), 1) < 0)
            throw new IllegalArgumentException("ir.sequence number_next_actual must be >= 0");
        for (String part : List.of(str(row.get("prefix")), str(row.get("suffix")))) {
            Matcher m = PLACEHOLDER.matcher(part);
            while (m.find())
                if (!List.of("year", "y", "month", "day", "doy").contains(m.group(1)))
                    throw new IllegalArgumentException("unknown sequence date placeholder: " + m.group());
        }
    }

    /** Odoo {@code ir.sequence.next_by_code}: picks the company-specific active sequence when present. */
    public static String nextByCode(Env env, String code) throws Exception {
        if (code == null || code.isBlank())
            throw new IllegalArgumentException("sequence code is required");
        Env root = new Env(env.reg, env.store);
        List<Integer> allowed = CompanyService.allowedCompanyIds(env);
        int best = 0;
        boolean bestScoped = false;
        for (int id : root.store.ids(MODEL)) {
            Map<String, Object> row = root.store.get(MODEL, id);
            if (row == null || !Values.bool(row.get("active")) || !code.equals(row.get("code"))) continue;
            List<Integer> companies = Values.idsOf(row.get("company_id"));
            if (!companies.isEmpty() && !allowed.isEmpty() && !allowed.containsAll(companies)) continue;
            boolean scoped = !companies.isEmpty();
            if (best == 0 || (scoped && !bestScoped) || (scoped == bestScoped && id < best)) {
                best = id;
                bestScoped = scoped;
            }
        }
        if (best == 0) throw new IllegalArgumentException("no active ir.sequence for code: " + code);
        return nextById(env, best, LocalDate.now());
    }

    /** Odoo {@code ir.sequence.next_by_id}. */
    public static String nextById(Env env, int id) throws Exception {
        return nextById(env, id, LocalDate.now());
    }

    /** Deterministic-date variant used for date-range rollover tests. */
    public static String nextById(Env env, int id, LocalDate date) throws Exception {
        Env root = new Env(env.reg, env.store);
        Map<String, Object> seq = root.store.get(MODEL, id);
        if (seq == null || !Values.bool(seq.get("active")))
            throw new IllegalArgumentException("unknown or inactive ir.sequence #" + id);
        validate(seq);
        int increment = integer(seq.get("number_increment"), 1);
        int padding = integer(seq.get("padding"), 0);
        String target = MODEL;
        int counterId = id;
        if (Values.bool(seq.get("use_date_range"))) {
            counterId = activeRange(root, id, date, seq);
            target = DATE_RANGE;
        }
        String key = MODEL + ":" + id + (counterId != id ? ":range:" + counterId : "");
        long number = root.store.nextSequence(key, increment);
        reflectNext(root.store, target, counterId, number + increment);
        return format(str(seq.get("prefix")), str(seq.get("suffix")), number, padding, date);
    }

    /** Formats an allocated number with Odoo date placeholders and zero padding. */
    public static String format(String prefix, String suffix, long number, int padding, LocalDate date) {
        Map<String, String> parts = Map.of(
                "year", String.format(Locale.ROOT, "%04d", date.getYear()),
                "y", String.format(Locale.ROOT, "%02d", date.getYear() % 100),
                "month", String.format(Locale.ROOT, "%02d", date.getMonthValue()),
                "day", String.format(Locale.ROOT, "%02d", date.getDayOfMonth()),
                "doy", String.format(Locale.ROOT, "%03d", date.getDayOfYear()));
        return substitute(str(prefix), parts)
                + (padding > 0 ? String.format(Locale.ROOT, "%0" + padding + "d", number)
                        : String.valueOf(number))
                + substitute(str(suffix), parts);
    }

    private static String substitute(String text, Map<String, String> parts) {
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String value = parts.get(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(value == null ? m.group() : value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static int activeRange(Env root, int sequenceId, LocalDate date, Map<String, Object> seq) {
        String today = date.toString();
        int found = 0;
        for (int id : root.store.ids(DATE_RANGE)) {
            Map<String, Object> row = root.store.get(DATE_RANGE, id);
            if (row == null || !Values.bool(row.get("active"))) continue;
            Object sid = row.get("sequence_id");
            if (sid == null || ((Number) sid).intValue() != sequenceId) continue;
            String from = str(row.get("date_from"));
            String to = str(row.get("date_to"));
            if ((from.isEmpty() || from.compareTo(today) <= 0)
                    && (to.isEmpty() || today.compareTo(to) <= 0)
                    && (found == 0 || id < found)) found = id;
        }
        if (found != 0) return found;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", date.getYear() + " " + str(seq.get("name")));
        vals.put("sequence_id", sequenceId);
        vals.put("date_from", date.withDayOfYear(1).toString());
        vals.put("date_to", date.withDayOfYear(date.lengthOfYear()).toString());
        vals.put("number_next_actual", integer(seq.get("number_next_actual"), 1));
        vals.put("active", true);
        return root.store.insertNew(DATE_RANGE, vals);
    }

    /** Keeps the visible number_next_actual field monotonic with the atomic store counter. */
    private static void reflectNext(Store store, String model, int id, long next) {
        Map<String, Object> row = store.get(model, id);
        if (row == null || number(row.get("number_next_actual"), 0L) >= next) return;
        Map<String, Object> updated = new LinkedHashMap<>(row);
        updated.put("number_next_actual", next);
        store.put(model, id, updated);
    }

    private static int integer(Object v, int fallback) {
        if (v instanceof Number n) return n.intValue();
        if (v instanceof String s) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    private static long number(Object v, long fallback) {
        if (v instanceof Number n) return n.longValue();
        if (v instanceof String s) {
            try { return Long.parseLong(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }
}
