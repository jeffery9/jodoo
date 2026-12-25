package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.meta.FieldDef;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Odoo-style {@code ir.actions.report} execution: QWeb template rendering over
 * real records, filename evaluation, attachment persistence and PDF/HTML/text
 * output using only the JDK (no third-party rendering engine).
 */
public final class ReportService {
    private static final Pattern FORMAT_NAME = Pattern.compile(
            "^['\"]?(.*?)['\"]?\\s*%\\s*\\((.*)\\)$", Pattern.DOTALL);
    private static final Pattern EXPR = Pattern.compile(
            "\\b(?:object|doc|record|o)\\s*\\.\\s*([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern COMPARISON = Pattern.compile(
            "^\\s*(.+?)\\s*(==|!=)\\s*(.+?)\\s*$");
    private static final int PDF_LINES_PER_PAGE = 54;

    public record Rendered(byte[] content, String mimetype, String filename) {
        public String text() { return new String(content, StandardCharsets.UTF_8); }
    }

    private ReportService() {}

    /** Resolves a report by its QWeb template name/key or xmlid and renders it. */
    public static Rendered renderByName(Env env, String reportName, List<Integer> resIds,
                                        String format) throws Exception {
        Map<String, Object> resolved = new LinkedHashMap<>(template(env, reportName));
        Map<String, Object> action = reportFor(env, reportName);
        if (action != null) mergeReportMetadata(resolved, action);
        if (resolved.get("model") == null && reportName.contains(".")) {
            try {
                XmlIds.Ref ref = XmlIds.ref(env, reportName);
                if (IrDefs.IR_ACTIONS_REPORT.equals(ref.model())) {
                    Map<String, Object> report = env.store.get(IrDefs.IR_ACTIONS_REPORT, ref.resId());
                    if (report != null) {
                        resolved.put("model", report.get("model"));
                        mergeReportMetadata(resolved, report);
                    }
                }
            } catch (IllegalArgumentException ignored) {
                // The QWeb view itself must declare the model.
            }
        }
        String model = str(resolved.get("model"));
        if (model == null || model.isBlank()) model = str(resolved.get("res_model"));
        List<Map<String, Object>> docs = readDocs(env, model, resIds);
        String type = format == null || format.isBlank()
                ? str(resolved.get("report_type")) : format;
        return produce(env, resolved, docs, resIds, type);
    }

    /** Renders a concrete {@code ir.actions.report} record. */
    public static Rendered render(Env env, int reportId, List<Integer> resIds,
                                  Map<String, Object> data) throws Exception {
        return render(env, reportId, resIds, data, null);
    }

    /** Renders a concrete {@code ir.actions.report} row, optionally overriding the format. */
    public static Rendered render(Env env, int reportId, List<Integer> resIds,
                                  Map<String, Object> data, String format) throws Exception {
        Map<String, Object> report = env.store.get(IrDefs.IR_ACTIONS_REPORT, reportId);
        if (report == null) throw new IllegalArgumentException("missing ir.actions.report row #" + reportId);
        String model = str(report.get("model"));
        String name = str(report.get("report_name"));
        List<Map<String, Object>> docs = readDocs(env, model, resIds);
        Map<String, Object> view = byName(env, name);
        Map<String, Object> template = view == null ? new LinkedHashMap<>() : new LinkedHashMap<>(view);
        template.putIfAbsent("arch", str(report.get("arch")));
        template.putIfAbsent("model", model);
        mergeReportMetadata(template, report);
        String type = format == null || format.isBlank() ? str(report.get("report_type")) : format;
        return produce(env, template, docs, resIds, type, data == null ? Map.of() : data);
    }

    private static void mergeReportMetadata(Map<String, Object> template, Map<String, Object> report) {
        if (template.get("name") == null) template.put("name", report.get("name"));
        if (template.get("print_report_name") == null)
            template.put("print_report_name", report.get("print_report_name"));
        if (template.get("attachment") == null) template.put("attachment", report.get("attachment"));
        if (template.get("attachment_use") == null)
            template.put("attachment_use", report.get("attachment_use"));
        if (template.get("report_type") == null) template.put("report_type", report.get("report_type"));
        if (template.get("model") == null) template.put("model", report.get("model"));
    }

    /** Finds a report action whose report_name or xmlid matches the requested template name. */
    private static Map<String, Object> reportFor(Env env, String reportName) throws Exception {
        if (reportName == null || reportName.isBlank()) return null;
        try {
            XmlIds.Ref ref = XmlIds.ref(env, reportName);
            if (IrDefs.IR_ACTIONS_REPORT.equals(ref.model()))
                return env.store.get(IrDefs.IR_ACTIONS_REPORT, ref.resId());
        } catch (IllegalArgumentException ignored) {
            // Fall through to report_name lookup.
        }
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_ACTIONS_REPORT, List.of(), List.of()))
            if (reportName.equals(row.get("report_name"))) return row;
        return null;
    }

    private static Rendered produce(Env env, Map<String, Object> row,
                                    List<Map<String, Object>> docs, List<Integer> resIds,
                                    String requestedType) throws Exception {
        return produce(env, row, docs, resIds, requestedType, Map.of());
    }

    private static Rendered produce(Env env, Map<String, Object> row,
                                    List<Map<String, Object>> docs, List<Integer> resIds,
                                    String requestedType, Map<String, Object> data) throws Exception {
        String type = requestedType == null || requestedType.isBlank() ? "qweb-pdf" : requestedType;
        String fmt = switch (type.toLowerCase(Locale.ROOT)) {
            case "pdf", "qweb-pdf" -> "qweb-pdf";
            case "html", "qweb-html" -> "qweb-html";
            case "text", "txt", "qweb-text" -> "qweb-text";
            default -> throw new IllegalArgumentException("unknown report type: " + type);
        };
        String model = str(row.get("model"));
        String body = renderTemplate(env, str(row.get("arch")), model, docs, data);
        String filename = safeFilename(str(row.get("print_report_name")), model,
                docs.isEmpty() ? Map.of() : docs.get(0), str(row.get("name")), resIds, fmt);
        byte[] content = switch (fmt) {
            case "qweb-html" -> htmlDocument(str(row.get("name")), body)
                    .getBytes(StandardCharsets.UTF_8);
            case "qweb-text" -> plainText(body).getBytes(StandardCharsets.UTF_8);
            default -> pdf(plainText(body), str(row.get("name")));
        };
        String mimetype = switch (fmt) {
            case "qweb-html" -> "text/html; charset=utf-8";
            case "qweb-text" -> "text/plain; charset=utf-8";
            default -> "application/pdf";
        };
        if (Values.bool(row.get("attachment_use")) && str(row.get("attachment")) != null
                && !str(row.get("attachment")).isBlank()) {
            for (Map<String, Object> doc : docs) {
                String attachmentName = safeFilename(str(row.get("attachment")), model, doc,
                        str(row.get("name")), resIds, fmt);
                Map<String, Object> vals = new LinkedHashMap<>();
                vals.put("name", attachmentName);
                vals.put("type", "binary");
                vals.put("mimetype", mimetype.split(";")[0]);
                vals.put("res_model", model);
                vals.put("res_id", doc.get("id"));
                vals.put("datas", Base64.getEncoder().encodeToString(content));
                AttachmentService.validateAndCreate(env, vals);
            }
        }
        return new Rendered(content, mimetype, filename);
    }

    private static Map<String, Object> template(Env env, String reportName) throws Exception {
        if (reportName == null || reportName.isBlank())
            throw new IllegalArgumentException("report_name is required");
        if (reportName.contains(".")) {
            try {
                XmlIds.Ref ref = XmlIds.ref(env, reportName);
                if (IrDefs.IR_UI_VIEW.equals(ref.model())) {
                    Map<String, Object> view = env.store.get(IrDefs.IR_UI_VIEW, ref.resId());
                    if (view != null) return view;
                }
                if (IrDefs.IR_ACTIONS_REPORT.equals(ref.model())) {
                    Map<String, Object> report = env.store.get(IrDefs.IR_ACTIONS_REPORT, ref.resId());
                    if (report != null) {
                        Map<String, Object> view = byName(env, str(report.get("report_name")));
                        if (view != null) return view;
                    }
                }
            } catch (IllegalArgumentException missingXmlid) {
                // Fall through to name/key lookup.
            }
        }
        Map<String, Object> view = byName(env, reportName);
        if (view == null) throw new IllegalArgumentException("missing QWeb template: " + reportName);
        return view;
    }

    private static Map<String, Object> byName(Env env, String name) throws Exception {
        if (name == null || name.isBlank()) return null;
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_UI_VIEW,
                List.of(List.of("type", "=", "qweb")), List.of())) {
            if (name.equals(row.get("key")) || name.equals(row.get("name"))) return row;
        }
        return null;
    }

    private static List<Map<String, Object>> readDocs(Env env, String model, List<Integer> ids) {
        if (model == null || model.isBlank())
            throw new IllegalArgumentException("report model is required");
        if (env.reg.model(model) == null)
            throw new IllegalArgumentException("unknown report model: " + model);
        List<Map<String, Object>> docs = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return docs;
        for (Map<String, Object> row : env.read(model, ids, List.of()))
            docs.add(new LinkedHashMap<>(row));
        return docs;
    }

    private static String renderTemplate(Env env, String arch, String model,
                                         List<Map<String, Object>> docs, Map<String, Object> data) {
        if (arch == null || arch.isBlank()) return "";
        Document doc = ViewService.parseArch(arch);
        Element root = doc.getDocumentElement();
        StringBuilder out = new StringBuilder();
        if ("t".equals(root.getTagName()) || "template".equals(root.getTagName())) {
            NodeList children = root.getChildNodes();
            for (int i = 0; i < children.getLength(); i++)
                renderNode(env, children.item(i), model, docs, null, "doc", data, out, false);
        } else {
            renderNode(env, root, model, docs, null, "doc", data, out, false);
        }
        return out.toString();
    }

    private static void renderNode(Env env, Node node, String model,
                                   List<Map<String, Object>> docs, Map<String, Object> record,
                                   String alias, Map<String, Object> data,
                                   StringBuilder out, boolean textOnly) {
        if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
            String text = node.getTextContent();
            out.append(textOnly ? text : escape(text));
            return;
        }
        if (node.getNodeType() != Node.ELEMENT_NODE) return;
        Element el = (Element) node;
        String condition = el.getAttribute("t-if");
        if (!condition.isBlank() && !truthy(env, model, record, alias, condition, data)) return;
        String foreach = el.getAttribute("t-foreach");
        if (!foreach.isBlank() && ("docs".equals(foreach.trim())
                || "records".equals(foreach.trim()))) {
            String itemAlias = el.getAttribute("t-as");
            String nextAlias = itemAlias.isBlank() ? "doc" : itemAlias.trim();
            for (Map<String, Object> item : docs)
                renderElement(env, el, model, docs, item, nextAlias, data, out, textOnly);
            return;
        }
        renderElement(env, el, model, docs, record, alias, data, out, textOnly);
    }

    private static void renderElement(Env env, Element el, String model,
                                      List<Map<String, Object>> docs, Map<String, Object> record,
                                      String alias, Map<String, Object> data,
                                      StringBuilder out, boolean textOnly) {
        String esc = el.getAttribute("t-esc");
        String field = el.getAttribute("t-field");
        String expr = !esc.isBlank() ? esc : field;
        if (!expr.isBlank()) {
            String value = display(env, model, record, alias, expr, data);
            out.append(textOnly ? value : escape(value));
            return;
        }
        if (textOnly) {
            NodeList children = el.getChildNodes();
            for (int i = 0; i < children.getLength(); i++)
                renderNode(env, children.item(i), model, docs, record, alias, data, out, true);
            return;
        }
        String tag = el.getTagName();
        if ("t".equals(tag)) {
            NodeList children = el.getChildNodes();
            for (int i = 0; i < children.getLength(); i++)
                renderNode(env, children.item(i), model, docs, record, alias, data, out, false);
            return;
        }
        out.append('<').append(tag);
        org.w3c.dom.NamedNodeMap attrs = el.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node a = attrs.item(i);
            String name = a.getNodeName();
            if (!name.startsWith("t-"))
                out.append(' ').append(name).append("=\"").append(escape(a.getNodeValue())).append('"');
            else if (name.startsWith("t-att-")) {
                String value = display(env, model, record, alias, a.getNodeValue(), data);
                out.append(' ').append(name.substring("t-att-".length()))
                        .append("=\"").append(escape(value)).append('"');
            }
        }
        out.append('>');
        NodeList children = el.getChildNodes();
        for (int i = 0; i < children.getLength(); i++)
            renderNode(env, children.item(i), model, docs, record, alias, data, out, false);
        out.append("</").append(tag).append('>');
    }

    private static boolean truthy(Env env, String model, Map<String, Object> record,
                                  String alias, String expression, Map<String, Object> data) {
        String expr = expression.trim();
        if ("True".equals(expr)) return true;
        if ("False".equals(expr) || "None".equals(expr)) return false;
        if (expr.startsWith("not ")) return !truthy(env, model, record, alias, expr.substring(4), data);
        Matcher cmp = COMPARISON.matcher(expr);
        if (cmp.matches()) {
            String left = display(env, model, record, alias, cmp.group(1), data);
            String right = display(env, model, record, alias, cmp.group(3), data);
            return "==".equals(cmp.group(2)) ? left.equals(right) : !left.equals(right);
        }
        String value = display(env, model, record, alias, expr, data);
        return !value.isEmpty() && !"False".equals(value) && !"0".equals(value)
                && !"None".equals(value);
    }

    private static String display(Env env, String model, Map<String, Object> record,
                                  String alias, String expression, Map<String, Object> data) {
        String expr = expression == null ? "" : expression.trim();
        if (expr.isEmpty()) return "";
        if (expr.startsWith("'") && expr.endsWith("'") && expr.length() >= 2)
            return expr.substring(1, expr.length() - 1);
        if (expr.startsWith("\"") && expr.endsWith("\"") && expr.length() >= 2)
            return expr.substring(1, expr.length() - 1);
        if ("True".equals(expr)) return "True";
        if ("False".equals(expr)) return "False";
        if ("None".equals(expr)) return "";
        Matcher dataCall = Pattern.compile("data\\.get\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)").matcher(expr);
        if (dataCall.matches() && data != null) {
            Object value = data.get(dataCall.group(1));
            return value == null ? "" : String.valueOf(value);
        }
        String field = expr;
        if (expr.contains(".")) {
            Matcher m = EXPR.matcher(expr);
            if (!m.matches()) return "";
            field = m.group(1);
        }
        if (record == null || !record.containsKey(field)) return "";
        Object value = record.get(field);
        if (value == null) return "";
        FieldDef def = env != null && env.reg.model(model) != null
                ? env.reg.model(model).fields.get(field) : null;
        if (def != null && !def.selection.isEmpty() && def.selection.contains(String.valueOf(value)))
            return def.labelFor(String.valueOf(value));
        return String.valueOf(value);
    }

    private static String safeFilename(String template, String model, Map<String, Object> record,
                                       String fallback, List<Integer> resIds, String type) {
        String name = fallback == null || fallback.isBlank() ? "report" : fallback;
        String ext = "qweb-html".equals(type) ? ".html" : "qweb-text".equals(type) ? ".txt" : ".pdf";
        if (template != null && !template.isBlank()) {
            Matcher fmt = FORMAT_NAME.matcher(template.trim());
            if (fmt.matches()) {
                String pattern = fmt.group(1).trim();
                for (String arg : fmt.group(2).split(",")) {
                    int idx = pattern.indexOf("%s");
                    if (idx < 0) break;
                    String value = display(null, model, record, "object", arg.trim(), Map.of());
                    pattern = pattern.substring(0, idx) + value + pattern.substring(idx + 2);
                }
                name = pattern;
            } else {
                name = display(null, model, record, "object", template, Map.of());
            }
        } else if (resIds != null && !resIds.isEmpty()) {
            name = name + "-" + String.join("-", resIds.stream().map(String::valueOf).toList());
        }
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\r\\n]+", "_").trim();
        if (cleaned.isEmpty()) cleaned = "report";
        return cleaned.endsWith(ext) ? cleaned : cleaned + ext;
    }

    private static String htmlDocument(String title, String body) {
        return "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<title>" + escape(title == null ? "Report" : title) + "</title>"
                + "<style>body{font:13px/1.5 Arial,sans-serif;color:#222;margin:28px}"
                + "table{border-collapse:collapse;width:100%}th,td{border:1px solid #ddd;padding:6px 8px;text-align:left}"
                + "th{background:#f5f5f5}</style></head><body>" + body + "</body></html>";
    }

    private static String plainText(String html) {
        return unescape(html.replaceAll("(?is)<(br|/tr|/p|/div|/h[1-6])\\s*/?>", "\n")
                .replaceAll("(?s)<[^>]+>", " "))
                .replaceAll("[ \\t]+", " ").replaceAll("\\n\\s*\\n+", "\n").trim();
    }

    private static String unescape(String text) {
        return text.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'");
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String str(Object value) { return value == null ? null : String.valueOf(value); }

    private static int num(Object value) {
        return value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value));
    }

    /** Emits a minimal valid multi-page PDF 1.4 document with WinAnsi Helvetica text. */
    static byte[] pdf(String text, String title) throws java.io.IOException {
        List<List<String>> pages = new ArrayList<>();
        List<String> current = new ArrayList<>();
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            while (line.length() > 92) {
                if (current.size() >= PDF_LINES_PER_PAGE) { pages.add(current); current = new ArrayList<>(); }
                current.add(line.substring(0, 92));
                line = line.substring(92);
            }
            if (current.size() >= PDF_LINES_PER_PAGE) { pages.add(current); current = new ArrayList<>(); }
            current.add(line);
        }
        if (!current.isEmpty() || pages.isEmpty()) pages.add(current);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<byte[]> objects = new ArrayList<>();
        StringBuilder content = new StringBuilder();
        for (List<String> lines : pages) {
            content.setLength(0);
            content.append("BT /F1 11 Tf 50 795 Td 14 TL\n");
            for (String line : lines) {
                content.append('(').append(pdfEscape(line)).append(") Tj T*\n");
            }
            content.append("ET");
            objects.add(content.toString().getBytes(StandardCharsets.ISO_8859_1));
        }
        int catalog = 1, pagesObj = 2, fontObj = 3, firstContent = 4;
        int objectCount = firstContent + pages.size();
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) {
            if (i > 0) kids.append(' ');
            kids.append(firstContent + pages.size() + i).append(" 0 R");
        }
        StringBuilder body = new StringBuilder("%PDF-1.4\n");
        int[] offsets = new int[objectCount + 1];
        offsets[catalog] = body.length();
        body.append(catalog).append(" 0 obj\n<< /Type /Catalog /Pages ").append(pagesObj)
                .append(" 0 R >>\nendobj\n");
        offsets[pagesObj] = body.length();
        body.append(pagesObj).append(" 0 obj\n<< /Type /Pages /Kids [").append(kids)
                .append("] /Count ").append(pages.size()).append(" >>\nendobj\n");
        offsets[fontObj] = body.length();
        body.append(fontObj).append(" 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
        for (int i = 0; i < pages.size(); i++) {
            int pageId = firstContent + pages.size() + i;
            offsets[pageId] = body.length();
            body.append(pageId).append(" 0 obj\n<< /Type /Page /Parent ").append(pagesObj)
                    .append(" 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 ")
                    .append(fontObj).append(" 0 R >> >> /Contents ").append(firstContent + i)
                    .append(" 0 R >>\nendobj\n");
        }
        for (int i = 0; i < pages.size(); i++) {
            int streamId = firstContent + i;
            offsets[streamId] = body.length();
            body.append(streamId).append(" 0 obj\n<< /Length ").append(objects.get(i).length)
                    .append(" >>\nstream\n");
            out.write(body.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(objects.get(i), 0, objects.get(i).length);
            body.setLength(0);
            body.append("\nendstream\nendobj\n");
        }
        int xref = body.length() + out.size();
        body.append("xref\n0 ").append(objectCount + 1).append("\n0000000000 65535 f \n");
        for (int i = 1; i <= objectCount; i++)
            body.append(String.format("%010d 00000 n \n", offsets[i]));
        body.append("trailer\n<< /Size ").append(objectCount + 1)
                .append(" /Root ").append(catalog).append(" 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        out.write(body.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static String pdfEscape(String line) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' || c == '(' || c == ')') out.append('\\').append(c);
            else out.append(c < 32 || c > 126 ? '?' : c);
        }
        return out.toString();
    }
}
