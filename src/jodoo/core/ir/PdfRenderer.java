package jodoo.core.ir;

import jodoo.core.integration.Neutralization;
import jodoo.core.orm.Env;

/**
 * SPI for turning rendered QWeb HTML into a PDF document, mirroring Odoo's
 * separation between QWeb report generation and the external PDF engine
 * (Odoo uses patched {@code wkhtmltopdf}). The JDK fallback keeps the core
 * runnable with zero third-party runtime dependencies when no engine is present.
 */
public interface PdfRenderer {
    String PARAMETER = "report.pdf.renderer";
    String SYSTEM_PROPERTY = "jodoo.report.pdf_renderer";
    String AUTO = "auto";
    String WKHTMLTOPDF = "wkhtmltopdf";
    String JDK_MINIMAL = "jdk-minimal";

    String name();

    boolean available();

    byte[] render(String html, PdfPageFormat format, String title) throws Exception;

    /** Resolves the configured renderer for the current database state. */
    static PdfRenderer resolve(Env env) {
        String choice = setting(env);
        return switch (choice) {
            case JDK_MINIMAL -> new MinimalJdkPdfRenderer();
            case WKHTMLTOPDF -> {
                WkHtmlToPdfRenderer external = new WkHtmlToPdfRenderer();
                if (!external.available())
                    throw new IllegalStateException("configured PDF renderer 'wkhtmltopdf' is unavailable: "
                            + WkHtmlToPdfRenderer.describeExecutable());
                yield external;
            }
            default -> {
                // Neutralized copies never spawn an external rendering process.
                if (!Neutralization.isNeutralized(env)) {
                    WkHtmlToPdfRenderer external = new WkHtmlToPdfRenderer();
                    if (external.available()) yield external;
                }
                yield new MinimalJdkPdfRenderer();
            }
        };
    }

    /** Returns {@code auto}, {@code wkhtmltopdf} or {@code jdk-minimal}. */
    static String setting(Env env) {
        String configured = null;
        if (env != null && env.reg != null && env.store != null) {
            Env root = env.sudo();
            if (root.reg.model(IrDefs.IR_CONFIG_PARAMETER) != null) {
                for (java.util.Map<String, Object> row : root.searchRead(IrDefs.IR_CONFIG_PARAMETER,
                        java.util.List.of(java.util.List.of("key", "=", PARAMETER)),
                        java.util.List.of("value"))) {
                    Object value = row.get("value");
                    if (value != null) configured = String.valueOf(value).trim();
                }
            }
        }
        if (configured == null || configured.isEmpty())
            configured = System.getProperty(SYSTEM_PROPERTY);
        if (configured == null) return AUTO;
        String normalized = configured.toLowerCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case WKHTMLTOPDF, "wkhtmltopdf-patched" -> WKHTMLTOPDF;
            case JDK_MINIMAL, "minimal", "jdk" -> JDK_MINIMAL;
            default -> AUTO;
        };
    }
}
