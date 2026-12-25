package jodoo.core.orm;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** R29: pure JDK RFC 4180 CSV import/export with Env-bound dry-run and rollback. */
public final class CsvService {
    /** Outcome of one CSV import; errors are 1-based data row numbers followed by the message. */
    public record ImportResult(int created, int updated, List<String> errors) {
        public boolean ok() { return errors.isEmpty(); }
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("created", created);
            out.put("updated", updated);
            out.put("errors", errors);
            return out;
        }
    }

    private CsvService() {}

    /** Parses RFC 4180 CSV with quoted fields, escaped quotes and CRLF/LF line endings. */
    public static List<List<String>> parse(String content, char delimiter) {
        List<List<String>> rows = new ArrayList<>();
        if (content == null || content.isEmpty()) return rows;
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < content.length() && content.charAt(i + 1) == '"') {
                        cell.append('"'); i++;
                    } else quoted = false;
                } else cell.append(c);
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == delimiter) {
                row.add(cell.toString()); cell.setLength(0);
            } else if (c == '\r') {
                if (i + 1 < content.length() && content.charAt(i + 1) == '\n') i++;
                row.add(cell.toString()); cell.setLength(0);
                rows.add(row); row = new ArrayList<>();
            } else if (c == '\n') {
                row.add(cell.toString()); cell.setLength(0);
                rows.add(row); row = new ArrayList<>();
            } else cell.append(c);
        }
        if (quoted) throw new IllegalArgumentException("unterminated quoted CSV field");
        if (!cell.isEmpty() || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    /** Formats rows as RFC 4180 CSV, neutralizing spreadsheet formula payloads by default. */
    public static String format(List<List<String>> rows, char delimiter) {
        return format(rows, delimiter, true);
    }

    /**
     * Formats rows as RFC 4180 CSV. When {@code neutralizeFormulas} is true, text cells
     * that a spreadsheet would interpret as formulas ({@code =}, {@code +}, {@code -},
     * {@code @}, including after leading whitespace) are prefixed with {@code '};
     * numeric literals such as negative amounts are left untouched.
     */
    public static String format(List<List<String>> rows, char delimiter,
                                boolean neutralizeFormulas) {
        StringBuilder out = new StringBuilder();
        for (List<String> row : rows) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) out.append(delimiter);
                String s = row.get(i) == null ? "" : row.get(i);
                if (neutralizeFormulas) s = neutralizeFormula(s);
                boolean quote = s.indexOf(delimiter) >= 0 || s.indexOf('"') >= 0
                        || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0;
                if (quote) out.append('"');
                for (int j = 0; j < s.length(); j++) {
                    char c = s.charAt(j);
                    if (c == '"') out.append('"');
                    out.append(c);
                }
                if (quote) out.append('"');
            }
            out.append("\r\n");
        }
        return out.toString();
    }

    private static String neutralizeFormula(String s) {
        if (s.isEmpty() || isNumericLiteral(s)) return s;
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        if (i < s.length() && "=+-@".indexOf(s.charAt(i)) >= 0) return "'" + s;
        return s;
    }

    private static boolean isNumericLiteral(String s) {
        try { Double.parseDouble(s); return true; }
        catch (NumberFormatException e) { return false; }
    }

    /**
     * Imports one CSV document atomically. The {@code id} column matches an existing
     * record id and {@code .id} carries an xmlid (module.name) for matching or creation.
     * Dry runs and any row error roll back the entire Env transaction.
     */
    public static ImportResult importCsv(Env env, String model, String content,
                                         char delimiter, boolean dryRun) throws Exception {
        return importRows(env, model, parse(content, delimiter), dryRun);
    }

    /** Imports pre-parsed tabular rows (CSV or XLSX) atomically with Env-bound rollback. */
    public static ImportResult importRows(Env env, String model,
                                          List<List<String>> rows, boolean dryRun) throws Exception {
        Model def = env.reg.model(model);
        if (def == null || def.abstractModel)
            throw new IllegalArgumentException("unknown concrete model " + model);
        if (rows == null || rows.isEmpty()) return new ImportResult(0, 0, List.of());
        List<String> header = rows.get(0);
        for (String col : header) {
            if (col.equals("id") || col.equals(".id")) continue;
            if (def.fields.get(col) == null)
                throw new IllegalArgumentException("unknown CSV column " + col + " for " + model);
        }
        int idCol = header.indexOf("id");
        int xmlidCol = header.indexOf(".id");
        int created = 0, updated = 0;
        List<String> errors = new ArrayList<>();
        env.beginTransaction();
        try {
            for (int r = 1; r < rows.size(); r++) {
                List<String> cells = rows.get(r);
                if (cells.stream().allMatch(s -> s == null || s.isEmpty())) continue;
                try {
                    Map<String, Object> vals = new LinkedHashMap<>();
                    for (int c = 0; c < header.size(); c++) {
                        String col = header.get(c);
                        if (col.equals("id") || col.equals(".id")) continue;
                        String raw = c < cells.size() ? cells.get(c) : "";
                        FieldDef f = def.fields.get(col);
                        if (raw == null || raw.isEmpty()) vals.put(col, null);
                        else vals.put(col, parseValue(env, f, raw.trim()));
                    }
                    Integer existing = null;
                    if (idCol >= 0 && idCol < cells.size() && !cells.get(idCol).isEmpty()) {
                        String rawId = cells.get(idCol).trim();
                        int candidate = Integer.parseInt(rawId);
                        if (env.store.get(model, candidate) == null)
                            throw new IllegalArgumentException("unknown record id " + candidate);
                        existing = candidate;
                    } else if (xmlidCol >= 0 && xmlidCol < cells.size() && !cells.get(xmlidCol).isEmpty()) {
                        String xmlid = cells.get(xmlidCol).trim();
                        if (xmlid.contains(".")) {
                            try {
                                int candidate = XmlIds.refId(env, xmlid);
                                if (env.store.get(model, candidate) != null) existing = candidate;
                            } catch (IllegalArgumentException ignored) {
                                // new xmlid: create the record below
                            }
                        }
                    }
                    if (existing == null) {
                        int id = env.create(model, vals);
                        created++;
                        if (xmlidCol >= 0 && xmlidCol < cells.size() && !cells.get(xmlidCol).isEmpty()) {
                            String xmlid = cells.get(xmlidCol).trim();
                            int dot = xmlid.indexOf('.');
                            if (dot <= 0 || dot == xmlid.length() - 1)
                                throw new IllegalArgumentException("invalid xmlid " + xmlid);
                            XmlIds.register(env, xmlid.substring(0, dot),
                                    xmlid.substring(dot + 1), model, id, true);
                        }
                    } else {
                        env.write(model, List.of(existing), vals);
                        updated++;
                    }
                } catch (Exception e) {
                    errors.add("row " + (r + 1) + ": " + e.getMessage());
                }
            }
            if (dryRun || !errors.isEmpty()) env.rollbackTransaction();
            else env.commitTransaction();
            return new ImportResult(created, updated, List.copyOf(errors));
        } catch (Exception e) {
            env.rollbackTransaction();
            throw e;
        }
    }

    /** Exports records as tabular rows; includes an "id" column followed by the requested fields. */
    public static List<List<String>> exportRows(Env env, String model, List<Integer> ids,
                                                List<String> fields) {
        Model def = env.reg.model(model);
        if (def == null || def.abstractModel)
            throw new IllegalArgumentException("unknown concrete model " + model);
        List<String> cols = new ArrayList<>();
        cols.add("id");
        if (fields == null || fields.isEmpty()) cols.addAll(def.fieldOrder());
        else cols.addAll(fields);
        List<List<String>> rows = new ArrayList<>();
        rows.add(cols);
        for (Map<String, Object> row : env.read(model, ids, cols)) {
            List<String> cells = new ArrayList<>();
            for (String col : cols) cells.add(cell(row.get(col)));
            rows.add(cells);
        }
        return rows;
    }

    /** Exports records to CSV; includes an "id" column followed by the requested fields. */
    public static String exportCsv(Env env, String model, List<Integer> ids,
                                   List<String> fields, char delimiter) {
        return format(exportRows(env, model, ids, fields), delimiter);
    }

    private static Object parseValue(Env env, FieldDef f, String raw) throws Exception {
        return switch (f.type) {
            case INTEGER -> Integer.parseInt(raw);
            case FLOAT, MONETARY -> Double.parseDouble(raw);
            case BOOLEAN -> switch (raw.toLowerCase(Locale.ROOT)) {
                case "1", "true", "t", "yes", "y" -> true;
                case "0", "false", "f", "no", "n" -> false;
                default -> throw new IllegalArgumentException("invalid boolean " + raw);
            };
            case MANY2ONE -> refValue(env, f, raw);
            case MANY2MANY, ONE2MANY -> {
                List<Object> out = new ArrayList<>();
                for (String part : raw.split(",")) {
                    String s = part.trim();
                    if (!s.isEmpty()) out.add(refValue(env, f, s));
                }
                yield out;
            }
            case REFERENCE, JSON -> Json.parse(raw);
            default -> raw;
        };
    }

    private static Object refValue(Env env, FieldDef f, String raw) {
        if (raw.matches("[0-9]+")) return Integer.parseInt(raw);
        if (raw.contains(".")) {
            try { return XmlIds.refId(env, raw); }
            catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("unknown xmlid " + raw + " for " + f.name);
            }
        }
        throw new IllegalArgumentException("invalid reference " + raw + " for " + f.name);
    }

    private static String cell(Object v) {
        if (v == null) return "";
        if (v instanceof List<?> l) {
            List<String> parts = new ArrayList<>();
            for (Object o : l) parts.add(String.valueOf(o));
            return String.join(",", parts);
        }
        if (v instanceof Map<?, ?>) return Json.stringify(v);
        return String.valueOf(v);
    }
}
