package jodoo.core.ir;

import jodoo.core.orm.Env;

import java.util.Locale;
import java.util.Map;

/**
 * Odoo-style {@code report.paperformat} resolved for an HTML-to-PDF rendering
 * pass. Values are expressed in millimetres and bounded so a hostile paperformat
 * record cannot pass arbitrary flags or oversized geometry to an external engine.
 */
public record PdfPageFormat(String pageSize, String orientation,
                            double marginTop, double marginBottom,
                            double marginLeft, double marginRight,
                            double headerSpacing, String headerText, String footerText,
                            boolean printBackground) {
    public static final PdfPageFormat A4 = new PdfPageFormat(
            "A4", "Portrait", 10, 10, 10, 10, 3, "", "", false);

    /** Resolves a {@code report.paperformat} id (or blank) into a bounded format. */
    public static PdfPageFormat from(Env env, Object paperformatId) {
        if (env == null || paperformatId == null) return A4;
        String raw = String.valueOf(paperformatId).trim();
        if (raw.isEmpty() || "False".equals(raw) || "None".equals(raw)) return A4;
        int id;
        try {
            id = Integer.parseInt(raw);
        } catch (NumberFormatException invalid) {
            return A4;
        }
        Map<String, Object> row = env.store.get(IrDefs.REPORT_PAPERFORMAT, id);
        return row == null ? A4 : from(row);
    }

    /** Builds a bounded format from a {@code report.paperformat} row. */
    public static PdfPageFormat from(Map<String, Object> row) {
        if (row == null) return A4;
        String size = allowlistedSize(row.get("format"));
        String orientation = "Landscape".equalsIgnoreCase(str(row.get("orientation")))
                ? "Landscape" : "Portrait";
        boolean displayHeader = flag(row.get("display_header"));
        boolean displayFooter = flag(row.get("display_footer"));
        String header = displayHeader ? plainHeader(str(row.get("header"))) : "";
        String footer = displayFooter ? plainHeader(str(row.get("footer"))) : "";
        if (footer.isEmpty() && displayFooter) footer = "[page] / [toPage]";
        return new PdfPageFormat(size, orientation,
                margin(row.get("margin_top"), 10), margin(row.get("margin_bottom"), 10),
                margin(row.get("margin_left"), 10), margin(row.get("margin_right"), 10),
                margin(row.get("header_spacing"), 3), header, footer,
                Boolean.TRUE.equals(row.get("print_background")));
    }

    private static boolean flag(Object raw) {
        if (raw == null) return false;
        if (raw instanceof Boolean b) return b;
        String value = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        return "true".equals(value) || "1".equals(value) || "t".equals(value);
    }

    private static String allowlistedSize(Object raw) {
        String value = str(raw);
        if (value == null) return "A4";
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "A3", "A4", "A5", "LETTER", "LEGAL", "TABLOID" ->
                    normalized.substring(0, 1) + normalized.substring(1).toLowerCase(Locale.ROOT);
            default -> "A4";
        };
    }

    private static double margin(Object raw, double fallback) {
        if (raw == null) return fallback;
        try {
            double value = Double.parseDouble(String.valueOf(raw));
            if (!Double.isFinite(value) || value < 0 || value > 100) return fallback;
            return value;
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    /** Strips markup and caps header/footer text before passing it as a CLI argument. */
    private static String plainHeader(String html) {
        if (html == null || html.isBlank()) return "";
        String text = html.replaceAll("(?is)<(br|/tr|/div|/p)\\s*/?>", " ")
                .replaceAll("(?s)<[^>]+>", " ")
                .replaceAll("\\s+", " ").trim();
        return text.length() > 160 ? text.substring(0, 160) : text;
    }

    private static String str(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value);
        return text.isEmpty() || "False".equals(text) || "None".equals(text) ? null : text;
    }
}
