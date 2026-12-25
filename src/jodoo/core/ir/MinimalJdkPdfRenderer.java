package jodoo.core.ir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Zero-dependency fallback PDF writer: emits a valid, minimal multi-page PDF 1.4
 * document from plain text using Helvetica. It deliberately does **not** perform
 * HTML/CSS layout — use {@link WkHtmlToPdfRenderer} for Odoo-compatible format,
 * styling and pagination.
 */
public final class MinimalJdkPdfRenderer implements PdfRenderer {
    private static final int LINES_PER_PAGE = 54;
    private static final int MAX_LINE_LENGTH = 92;

    @Override
    public String name() { return JDK_MINIMAL; }

    @Override
    public boolean available() { return true; }

    @Override
    public byte[] render(String html, PdfPageFormat format, String title) throws IOException {
        return render(plainText(html), title);
    }

    /** Emits a minimal valid multi-page PDF 1.4 document with WinAnsi Helvetica text. */
    public static byte[] render(String text, String title) throws IOException {
        List<List<String>> pages = new ArrayList<>();
        List<String> current = new ArrayList<>();
        for (String raw : (text == null ? "" : text).split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            while (line.length() > MAX_LINE_LENGTH) {
                if (current.size() >= LINES_PER_PAGE) { pages.add(current); current = new ArrayList<>(); }
                current.add(line.substring(0, MAX_LINE_LENGTH));
                line = line.substring(MAX_LINE_LENGTH);
            }
            if (current.size() >= LINES_PER_PAGE) { pages.add(current); current = new ArrayList<>(); }
            current.add(line);
        }
        if (!current.isEmpty() || pages.isEmpty()) pages.add(current);

        List<byte[]> streams = new ArrayList<>();
        for (List<String> lines : pages) {
            StringBuilder content = new StringBuilder("BT /F1 11 Tf 50 795 Td 14 TL\n");
            for (String line : lines)
                content.append('(').append(pdfEscape(line)).append(") Tj T*\n");
            content.append("ET");
            streams.add(content.toString().getBytes(StandardCharsets.ISO_8859_1));
        }
        int catalog = 1, pagesObj = 2, fontObj = 3, infoObj = 4;
        int objectCount = 4 + 2 * pages.size();
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) {
            if (i > 0) kids.append(' ');
            kids.append(5 + 2 * i).append(" 0 R");
        }
        // PDF 1.4 binary comment makes the file recognizable to macOS Preview and QuickLook.
        StringBuilder body = new StringBuilder("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n");
        int[] offsets = new int[objectCount + 1];
        offsets[catalog] = body.length();
        body.append(catalog).append(" 0 obj\n<< /Type /Catalog /Pages ").append(pagesObj)
                .append(" 0 R >>\nendobj\n");
        offsets[pagesObj] = body.length();
        body.append(pagesObj).append(" 0 obj\n<< /Type /Pages /Kids [").append(kids)
                .append("] /Count ").append(pages.size()).append(" >>\nendobj\n");
        offsets[fontObj] = body.length();
        body.append(fontObj).append(" 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
        offsets[infoObj] = body.length();
        body.append(infoObj).append(" 0 obj\n<< /Title (").append(pdfEscape(title == null ? "Report" : title))
                .append(") /Producer (jodoo-minimal) >>\nendobj\n");
        for (int i = 0; i < pages.size(); i++) {
            int pageId = 5 + 2 * i, contentId = pageId + 1;
            offsets[pageId] = body.length();
            body.append(pageId).append(" 0 obj\n<< /Type /Page /Parent ").append(pagesObj)
                    .append(" 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 ")
                    .append(fontObj).append(" 0 R >> >> /Contents ").append(contentId)
                    .append(" 0 R >>\nendobj\n");
            byte[] stream = streams.get(i);
            offsets[contentId] = body.length();
            body.append(contentId).append(" 0 obj\n<< /Length ").append(stream.length)
                    .append(" >>\nstream\n")
                    .append(new String(stream, StandardCharsets.ISO_8859_1))
                    .append("\nendstream\nendobj\n");
        }
        int xref = body.length();
        body.append("xref\n0 ").append(objectCount + 1).append("\n0000000000 65535 f \n");
        for (int i = 1; i <= objectCount; i++)
            body.append(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[i]));
        body.append("trailer\n<< /Size ").append(objectCount + 1)
                .append(" /Root ").append(catalog).append(" 0 R /Info ").append(infoObj)
                .append(" 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        return body.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    static String pdfEscape(String line) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' || c == '(' || c == ')') out.append('\\').append(c);
            else out.append(c < 32 || c > 126 ? '?' : c);
        }
        return out.toString();
    }

    private static String plainText(String html) {
        return ReportService.plainText(html);
    }
}
