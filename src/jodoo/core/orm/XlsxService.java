package jodoo.core.orm;

import jodoo.core.orm.CsvService;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Pure-JDK OOXML (.xlsx) import/export over the generic {@link Env} and {@link CsvService} row pipeline.
 *
 * <p>Reads the first worksheet with shared strings or inline strings, and writes a
 * minimal inline-string workbook. ZIP entries and XML expansion are bounded to
 * prevent decompression bombs and XXE; all paths are validated against traversal.</p>
 */
public final class XlsxService {
    private static final int MAX_ENTRIES = 200;
    private static final int MAX_ENTRY_BYTES = 16 * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 64L * 1024 * 1024;
    private static final String MAIN_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String PKG_REL_NS = "http://schemas.openxmlformats.org/package/2006/relationships";

    private XlsxService() {}

    /** Imports a base64-encoded XLSX workbook through {@link CsvService#importRows}. */
    public static CsvService.ImportResult importXlsx(Env env, String model,
                                                     String base64, boolean dryRun) throws Exception {
        if (base64 == null || base64.isBlank())
            throw new IllegalArgumentException("base64 xlsx content is required");
        byte[] bytes;
        try { bytes = Base64.getMimeDecoder().decode(base64.trim()); }
        catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid base64 xlsx content", e);
        }
        return importRows(env, model, read(bytes), dryRun);
    }

    /** Imports parsed XLSX rows with the same atomic Env transaction and dry-run semantics as CSV. */
    public static CsvService.ImportResult importRows(Env env, String model,
                                                     List<List<String>> rows, boolean dryRun)
            throws Exception {
        return CsvService.importRows(env, model, rows, dryRun);
    }

    /** Exports records to a base64-encoded XLSX workbook. */
    public static String exportXlsx(Env env, String model, List<Integer> ids, List<String> fields) {
        return Base64.getEncoder().encodeToString(write(CsvService.exportRows(env, model, ids, fields)));
    }

    /** Parses the first worksheet of an XLSX archive into tabular rows. */
    public static List<List<String>> read(byte[] xlsx) throws IOException {
        if (xlsx == null || xlsx.length == 0 || xlsx.length > MAX_TOTAL_BYTES)
            throw new IllegalArgumentException("invalid xlsx archive size");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entries.size() >= MAX_ENTRIES)
                    throw new IllegalArgumentException("xlsx contains too many entries");
                String name = entry.getName();
                if (name.startsWith("/") || name.contains("..") || name.contains("\\"))
                    throw new IllegalArgumentException("unsafe xlsx entry: " + name);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = zip.read(buffer)) >= 0) {
                    total += n;
                    if (total > MAX_TOTAL_BYTES || out.size() + n > MAX_ENTRY_BYTES)
                        throw new IllegalArgumentException("xlsx entry exceeds size limit");
                    out.write(buffer, 0, n);
                }
                if (!entry.isDirectory()) entries.put(name, out.toByteArray());
                zip.closeEntry();
            }
        }
        byte[] workbook = entries.get("xl/workbook.xml");
        if (workbook == null) throw new IllegalArgumentException("invalid xlsx: missing xl/workbook.xml");
        Document wb = xml(workbook);
        NodeList sheets = wb.getElementsByTagNameNS(MAIN_NS, "sheet");
        if (sheets.getLength() == 0) throw new IllegalArgumentException("invalid xlsx: no worksheet");
        Element first = (Element) sheets.item(0);
        String relId = first.getAttributeNS(REL_NS, "id");
        if (relId.isEmpty()) relId = first.getAttribute("r:id");
        byte[] rels = entries.get("xl/_rels/workbook.xml.rels");
        String target = relId.isEmpty() ? "worksheets/sheet1.xml" : sheetTarget(rels, relId);
        String path = resolveSheetPath(target);
        byte[] sheet = entries.get(path);
        if (sheet == null) throw new IllegalArgumentException("invalid xlsx: missing " + path);
        List<String> shared = entries.containsKey("xl/sharedStrings.xml")
                ? sharedStrings(entries.get("xl/sharedStrings.xml")) : List.of();
        return parseSheet(xml(sheet), shared);
    }

    /** Serializes tabular rows into a minimal OOXML workbook. */
    public static byte[] write(List<List<String>> rows) {
        StringBuilder sheet = new StringBuilder();
        sheet.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
                .append("<worksheet xmlns=\"").append(MAIN_NS).append("\"><sheetData>");
        int rowIndex = 0;
        for (List<String> row : rows) {
            rowIndex++;
            sheet.append("<row r=\"").append(rowIndex).append("\">");
            int col = 0;
            for (String value : row) {
                sheet.append("<c r=\"").append(cellRef(col, rowIndex))
                        .append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        .append(escape(value == null ? "" : value))
                        .append("</t></is></c>");
                col++;
            }
            sheet.append("</row>");
        }
        sheet.append("</sheetData></worksheet>");
        String contentTypes = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                + "</Types>";
        String rootRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"" + PKG_REL_NS + "\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
                + "</Relationships>";
        String workbook = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<workbook xmlns=\"" + MAIN_NS + "\" xmlns:r=\"" + REL_NS + "\">"
                + "<sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>";
        String wbRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"" + PKG_REL_NS + "\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "</Relationships>";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            writeEntry(zip, "[Content_Types].xml", contentTypes);
            writeEntry(zip, "_rels/.rels", rootRels);
            writeEntry(zip, "xl/workbook.xml", workbook);
            writeEntry(zip, "xl/_rels/workbook.xml.rels", wbRels);
            writeEntry(zip, "xl/worksheets/sheet1.xml", sheet.toString());
        } catch (IOException e) {
            throw new IllegalStateException("cannot write xlsx archive", e);
        }
        return out.toByteArray();
    }

    private static void writeEntry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static Document xml(byte[] bytes) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new InputSource(new ByteArrayInputStream(bytes)));
        } catch (Exception e) {
            throw new IOException("invalid xlsx XML", e);
        }
    }

    private static String sheetTarget(byte[] rels, String relId) throws IOException {
        if (rels == null) return "worksheets/sheet1.xml";
        NodeList list = xml(rels).getElementsByTagNameNS(PKG_REL_NS, "Relationship");
        for (int i = 0; i < list.getLength(); i++) {
            Element el = (Element) list.item(i);
            if (relId.equals(el.getAttribute("Id"))) {
                String target = el.getAttribute("Target");
                if (target.isEmpty()) break;
                return target;
            }
        }
        throw new IllegalArgumentException("invalid xlsx: unknown worksheet relationship");
    }

    private static String resolveSheetPath(String target) {
        String path = target.startsWith("/") ? target.substring(1) : "xl/" + target;
        java.nio.file.Path normalized = java.nio.file.Path.of(path).normalize();
        String result = normalized.toString().replace('\\', '/');
        if (result.startsWith("/") || result.contains("..") || !result.startsWith("xl/"))
            throw new IllegalArgumentException("unsafe xlsx sheet path: " + target);
        return result;
    }

    private static List<String> sharedStrings(byte[] bytes) throws IOException {
        Document doc = xml(bytes);
        NodeList items = doc.getElementsByTagNameNS(MAIN_NS, "si");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < items.getLength(); i++) out.add(textOf(items.item(i)));
        return out;
    }

    private static List<List<String>> parseSheet(Document doc, List<String> shared) {
        List<List<String>> rows = new ArrayList<>();
        NodeList rowNodes = doc.getElementsByTagNameNS(MAIN_NS, "row");
        for (int r = 0; r < rowNodes.getLength(); r++) {
            Element row = (Element) rowNodes.item(r);
            NodeList cells = row.getElementsByTagNameNS(MAIN_NS, "c");
            List<String> values = new ArrayList<>();
            int nextCol = 0;
            for (int c = 0; c < cells.getLength(); c++) {
                Element cell = (Element) cells.item(c);
                int col = columnIndex(cell.getAttribute("r"));
                if (col < 0) col = nextCol;
                while (values.size() < col) values.add("");
                String type = cell.getAttribute("t");
                String text;
                if ("s".equals(type)) {
                    int index = Integer.parseInt(textOf(cell).trim());
                    if (index < 0 || index >= shared.size())
                        throw new IllegalArgumentException("invalid shared string index " + index);
                    text = shared.get(index);
                } else if ("inlineStr".equals(type)) {
                    text = textOf(cell);
                } else {
                    text = childText(cell, "v");
                }
                values.add(text);
                nextCol = col + 1;
            }
            while (!values.isEmpty() && values.get(values.size() - 1).isEmpty()) values.remove(values.size() - 1);
            if (!values.isEmpty()) rows.add(values);
        }
        return rows;
    }

    private static String textOf(Node node) {
        StringBuilder out = new StringBuilder();
        collectText(node, out);
        return out.toString();
    }

    private static void collectText(Node node, StringBuilder out) {
        if (node == null) return;
        if (node.getNodeType() == Node.TEXT_NODE) out.append(node.getNodeValue());
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) collectText(children.item(i), out);
    }

    private static String childText(Element parent, String localName) {
        NodeList nodes = parent.getElementsByTagNameNS(MAIN_NS, localName);
        return nodes.getLength() == 0 ? "" : textOf(nodes.item(0));
    }

    private static int columnIndex(String ref) {
        if (ref == null || ref.isEmpty()) return -1;
        int col = 0;
        for (int i = 0; i < ref.length(); i++) {
            char ch = Character.toUpperCase(ref.charAt(i));
            if (ch >= 'A' && ch <= 'Z') col = col * 26 + (ch - 'A' + 1);
            else break;
        }
        return col == 0 ? -1 : col - 1;
    }

    private static String cellRef(int col, int row) {
        StringBuilder letters = new StringBuilder();
        int n = col + 1;
        while (n > 0) {
            n--;
            letters.insert(0, (char) ('A' + (n % 26)));
            n /= 26;
        }
        return letters.append(row).toString();
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '&') out.append("&amp;");
            else if (c == '<') out.append("&lt;");
            else if (c == '>') out.append("&gt;");
            else if (c == '"') out.append("&quot;");
            else if (c == '\'') out.append("&apos;");
            else if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') out.append(c);
        }
        return out.toString();
    }
}
