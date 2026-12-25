package jodoo.core.ir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Odoo-aligned HTML-to-PDF engine backed by patched {@code wkhtmltopdf}, the same
 * external renderer Odoo uses for QWeb reports. HTML is fed on stdin and the PDF
 * is read from stdout, so no temporary files are created. Local file access,
 * JavaScript and external links are disabled by default; a bounded process
 * timeout and output caps keep hostile report content from exhausting resources.
 */
public final class WkHtmlToPdfRenderer implements PdfRenderer {
    private static final int TIMEOUT_MILLIS = 30_000;
    private static final int MAX_HTML_BYTES = 8 * 1024 * 1024;
    private static final int MAX_PDF_BYTES = 64 * 1024 * 1024;
    private static final int MAX_STDERR_BYTES = 8 * 1024;

    private static volatile String executableOverride;
    private static volatile String cachedKey;
    private static volatile String cachedPath;

    public WkHtmlToPdfRenderer() {}

    /** Test/configuration override for the executable (nullable to restore discovery). */
    public static void setExecutable(String path) {
        executableOverride = path == null || path.isBlank() ? null : path.trim();
        cachedKey = null;
        cachedPath = null;
    }

    public static String executable() {
        String override = executableOverride;
        if (override != null) return override;
        String sys = System.getProperty("jodoo.report.wkhtmltopdf");
        return sys != null && !sys.isBlank() ? sys.trim() : "wkhtmltopdf";
    }

    public static String describeExecutable() { return executable(); }

    @Override
    public String name() { return WKHTMLTOPDF; }

    @Override
    public boolean available() { return findExecutable() != null; }

    private static String findExecutable() {
        String key = executable();
        if (key == null || key.isBlank()) return null;
        if (key.equals(cachedKey)) return cachedPath;
        String found = null;
        Path path = Path.of(key);
        if (path.isAbsolute()) {
            if (Files.isRegularFile(path) && Files.isExecutable(path)) found = path.toString();
        } else {
            String envPath = System.getenv("PATH");
            if (envPath != null) {
                for (String dir : envPath.split(File.pathSeparator)) {
                    if (dir.isBlank()) continue;
                    Path candidate = Path.of(dir, key);
                    if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                        found = candidate.toString();
                        break;
                    }
                }
            }
            if (found == null && Files.isRegularFile(path) && Files.isExecutable(path)) found = key;
        }
        cachedKey = key;
        cachedPath = found;
        return found;
    }

    @Override
    public byte[] render(String html, PdfPageFormat format, String title) throws Exception {
        String binary = findExecutable();
        if (binary == null)
            throw new IllegalStateException("wkhtmltopdf executable is not available: " + executable());
        byte[] input = (html == null ? "" : html).getBytes(StandardCharsets.UTF_8);
        if (input.length > MAX_HTML_BYTES)
            throw new IllegalArgumentException("report HTML exceeds " + MAX_HTML_BYTES + " bytes");
        PdfPageFormat fmt = format == null ? PdfPageFormat.A4 : format;
        List<String> command = new ArrayList<>();
        command.add(binary);
        command.addAll(List.of("--quiet", "--no-outline", "--print-media-type",
                "--disable-javascript", "--disable-local-file-access", "--disable-external-links",
                "--load-error-handling", "ignore", "--encoding", "UTF-8",
                "--page-size", fmt.pageSize(), "--orientation", fmt.orientation(),
                "--margin-top", mm(fmt.marginTop()), "--margin-bottom", mm(fmt.marginBottom()),
                "--margin-left", mm(fmt.marginLeft()), "--margin-right", mm(fmt.marginRight())));
        if (title != null && !title.isBlank()) {
            command.add("--title");
            command.add(safeArg(title));
        }
        if (!fmt.headerText().isEmpty()) {
            command.add("--header-center");
            command.add(fmt.headerText());
        }
        if (!fmt.footerText().isEmpty()) {
            command.add("--footer-center");
            command.add(fmt.footerText());
        }
        if (!fmt.headerText().isEmpty() || !fmt.footerText().isEmpty()) {
            command.add("--header-spacing");
            command.add(mm(fmt.headerSpacing()));
        }
        command.add("-");
        command.add("-");

        ProcessBuilder builder = new ProcessBuilder(command);
        Process process = builder.start();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<?> writer = pool.submit(() -> {
                try (OutputStream out = process.getOutputStream()) {
                    out.write(input);
                } catch (IOException ignored) {
                    // The engine can exit before consuming all input; stdout/stderr report the cause.
                }
            });
            Future<byte[]> stdout = pool.submit(() -> readBounded(process.getInputStream(), MAX_PDF_BYTES));
            Future<String> stderr = pool.submit(() -> new String(
                    readBounded(process.getErrorStream(), MAX_STDERR_BYTES), StandardCharsets.UTF_8));
            if (!process.waitFor(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("wkhtmltopdf exceeded " + TIMEOUT_MILLIS + " ms");
            }
            try {
                writer.get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // Only relevant when writing failed; the exit code and stderr decide success.
            }
            byte[] pdf = stdout.get(5, TimeUnit.SECONDS);
            String error = stderr.get(5, TimeUnit.SECONDS);
            int code = process.exitValue();
            if (code != 0)
                throw new IllegalStateException("wkhtmltopdf failed (exit " + code + "): "
                        + truncate(error));
            if (pdf.length < 8 || !new String(pdf, 0, 5, StandardCharsets.ISO_8859_1).startsWith("%PDF-"))
                throw new IllegalStateException("wkhtmltopdf did not produce a PDF document: "
                        + truncate(error));
            return pdf;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IllegalStateException("wkhtmltopdf interrupted", interrupted);
        } finally {
            pool.shutdownNow();
            process.destroy();
        }
    }

    private static String mm(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String safeArg(String text) {
        return text.replaceAll("[\\r\\n\\x00]+", " ").trim();
    }

    private static String truncate(String text) {
        String clean = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        return clean.length() > 400 ? clean.substring(0, 400) : clean;
    }

    private static byte[] readBounded(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) >= 0) {
            if (out.size() + read > limit) {
                out.reset();
                break;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
