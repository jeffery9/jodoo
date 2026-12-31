package jodoo.core.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads the physical files of a resolved bundle, compiles SCSS to CSS, minifies
 * and merges the js/css kinds, and concatenates XML templates without minification.
 *
 * <p>Odoo writes these products to {@code ir.attachment} with a checksum, not to a
 * local file cache. {@code debug=assets} skips minification and serves original
 * sources. XML is served by {@code /web/webclient/qweb/} through {@link #qweb}.</p>
 */
public final class AssetBundleCompiler {
    private static final int MAX_NESTING = 16;

    private AssetBundleCompiler() {}

    /** Returns the merged content for one compiled css/js bundle kind. */
    public static String content(AssetPipeline.Bundle bundle, String kind, boolean debugAssets) {
        if (!"css".equals(kind) && !"js".equals(kind))
            throw new IllegalArgumentException("unsupported compiled asset type: " + kind);
        StringBuilder out = new StringBuilder();
        for (AssetPipeline.Asset asset : bundle.assets()) {
            boolean style = "css".equals(asset.kind()) || "scss".equals(asset.kind());
            if (!("css".equals(kind) ? style : "js".equals(asset.kind()))) continue;
            out.append("/* ").append(asset.url()).append(" */\n");
            String source = AssetPipeline.source(asset);
            if ("scss".equals(asset.kind())) source = scss(source);
            else source = stripEsmSyntax(source, esmNamespace(asset.url()));
            out.append("{\n").append(debugAssets ? source : minify(source, kind)).append("\n}\n");
        }
        return out.toString();
    }

    /** Namespace holding the compatibility facade for a module's static imports. */
    public static String esmNamespace(String url) {
        return url != null && (url.contains("/runtime/") || url.endsWith("/app.js"))
                ? "runtime" : "sdk";
    }

    /**
     * Converts native ES module syntax into classic script syntax for merged
     * asset bundles and generated ES-module bundle execution wrappers.
     * Static imports and re-exports are resolved by the browser loader or by
     * the bundle's ordered module table; declarations stay in place.
     */
    public static String stripEsmSyntax(String source) {
        return stripEsmSyntax(source, "sdk");
    }

    public static String stripEsmSyntax(String source, String namespace) {
        String target = "runtime".equals(namespace)
                ? "globalThis.jodooRuntime" : "globalThis.jodooSDK";
        StringBuilder out = new StringBuilder();
        boolean inImport = false;
        boolean inExportList = false;
        for (String line : source.split("\n", -1)) {
            String trimmed = line.trim();
            if (inExportList) {
                if (trimmed.endsWith(";")) inExportList = false;
                continue;
            }
            if (inImport) {
                if (trimmed.endsWith(";") || trimmed.endsWith("from")) inImport = false;
                continue;
            }
            java.util.regex.Matcher ns = Pattern.compile(
                    "^\\s*import\\s*\\*\\s*as\\s+([\\w$]+)\\s*from\\s*\"[^\"]+\";\\s*$").matcher(line);
            if (ns.matches()) {
                out.append("const ").append(ns.group(1)).append(" = globalThis.jodooSDK;\n");
                continue;
            }
            java.util.regex.Matcher imp = Pattern.compile(
                    "^\\s*import\\s*\\{([^}]+)\\}\\s*from\\s*\"([^\"]+)\";\\s*$").matcher(line);
            if (imp.matches()) {
                List<String> decls = new ArrayList<>();
                for (String raw : imp.group(1).split(",")) {
                    String name = raw.trim();
                    if (!name.isEmpty()) decls.add(name + " = " + target + "." + name);
                }
                if (!decls.isEmpty()) out.append("const ").append(String.join(", ", decls)).append(";\n");
                continue;
            }
            if (trimmed.startsWith("import ") && trimmed.endsWith(";") && !trimmed.contains("("))
                continue;
            if (trimmed.startsWith("import ") && !trimmed.contains("(")) {
                if (!trimmed.endsWith(";")) inImport = true;
                continue;
            }
            if (trimmed.startsWith("export * from ")
                    || (trimmed.startsWith("export {") && trimmed.contains(" from ")))
                continue;
            if (trimmed.startsWith("export {") || trimmed.startsWith("export const {")) {
                if (!trimmed.endsWith(";")) inExportList = true;
                continue;
            }
            if (trimmed.startsWith("export "))
                out.append(line.replaceFirst("^(\\s*)export ", "$1"));
            else
                out.append(line);
            out.append('\n');
        }
        return out.toString();
    }

    /**
     * QWeb/OWL templates are concatenated verbatim under one {@code <templates>}
     * root; they are never minified. A single root keeps the response a valid
     * {@code application/xml} document when several addons declare templates.
     */
    public static String qweb(AssetPipeline.Bundle bundle) {
        StringBuilder out = new StringBuilder("<templates>\n");
        for (AssetPipeline.Asset asset : bundle.assets()) {
            if (!"xml".equals(asset.kind())) continue;
            out.append("<!-- ").append(asset.url()).append(" -->\n");
            out.append(innerTemplates(AssetPipeline.source(asset))).append('\n');
        }
        return out.append("</templates>\n").toString();
    }

    private static String innerTemplates(String source) {
        String stripped = source.replaceFirst("^\\s*<\\?xml[^>]*\\?>\\s*", "");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?s)^\\s*<templates[^>]*>(.*)</templates>\\s*$").matcher(stripped);
        if (!m.matches()) return stripped.trim();
        return m.group(1).replaceFirst("^\\r?\\n", "").replaceAll("\\r?\\n\\s*$", "");
    }

    /** Conservative minification: comments and redundant whitespace only, never code rewriting. */
    public static String minify(String source, String kind) {
        return switch (kind) {
            case "css" -> css(source);
            case "js" -> js(source);
            default -> source;
        };
    }

    private static String css(String source) {
        String noComments = source.replaceAll("/\\*[\\s\\S]*?\\*/", "");
        return noComments.replaceAll("[ \\t]*\\r?\\n[ \\t]*", "\n")
                .replaceAll("\\s*([{}:;,])\\s*", "$1")
                .replaceAll("\\n{2,}", "\n").trim();
    }

    private static String js(String source) {
        StringBuilder out = new StringBuilder();
        char quote = 0;
        boolean lineComment = false;
        boolean blockComment = false;
        boolean template = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (lineComment) {
                if (c == '\n') { lineComment = false; out.append(c); }
                continue;
            }
            if (blockComment) {
                if (c == '*' && next == '/') { blockComment = false; i++; }
                continue;
            }
            if (quote != 0) {
                out.append(c);
                if (c == '\\' && next != 0) { out.append(next); i++; }
                else if (c == quote) quote = 0;
                continue;
            }
            if (template) {
                out.append(c);
                if (c == '\\' && next != 0) { out.append(next); i++; }
                else if (c == '`') template = false;
                continue;
            }
            if (c == '/' && next == '/') { lineComment = true; i++; continue; }
            if (c == '/' && next == '*') { blockComment = true; i++; continue; }
            if (c == '"' || c == '\'') { quote = c; out.append(c); continue; }
            if (c == '`') { template = true; out.append(c); continue; }
            out.append(c);
        }
        StringBuilder trimmed = new StringBuilder();
        for (String line : out.toString().split("\n", -1)) {
            String t = line.replaceAll("[ \\t]+$", "");
            if (t.isEmpty()) continue;
            trimmed.append(t).append('\n');
        }
        return trimmed.toString().trim();
    }

    /**
     * Compiles the SCSS subset used by asset bundles: {@code $variables},
     * {@code //} comments, nested rules and the {@code &} parent selector.
     * Unsupported SCSS constructs are rejected instead of silently emitted.
     */
    public static String scss(String source) {
        Map<String, String> variables = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        for (String raw : source.split("\n", -1)) {
            String line = raw;
            int comment = line.indexOf("//");
            if (comment >= 0 && !insideQuotes(line, comment)) line = line.substring(0, comment);
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("$") && line.contains(":")) {
                if (line.indexOf('{') >= 0 || line.indexOf('}') >= 0)
                    throw new IllegalArgumentException("unsupported SCSS declaration: " + line);
                int colon = line.indexOf(':');
                String value = line.substring(colon + 1).trim();
                if (value.endsWith(";")) value = value.substring(0, value.length() - 1).trim();
                variables.put(line.substring(0, colon).trim(), value);
                continue;
            }
            if (line.contains("@") || line.contains("%"))
                throw new IllegalArgumentException("unsupported SCSS construct: " + line);
            lines.add(substitute(line, variables));
        }
        StringBuilder out = new StringBuilder();
        rules(lines, 0, "", out, null, 0);
        return out.toString().trim();
    }

    private static boolean insideQuotes(String line, int at) {
        char quote = 0;
        for (int i = 0; i < at; i++) {
            char c = line.charAt(i);
            if (quote == 0 && (c == '"' || c == '\'')) quote = c;
            else if (quote != 0 && c == quote) quote = 0;
        }
        return quote != 0;
    }

    private static String substitute(String line, Map<String, String> variables) {
        String out = line;
        for (Map.Entry<String, String> e : variables.entrySet())
            out = out.replace(e.getKey(), e.getValue());
        return out;
    }

    /** Flattens nested selectors into plain CSS rules with bounded recursion. */
    private static int rules(List<String> lines, int at, String parent, StringBuilder out,
                             List<String> declarations, int depth) {
        if (depth > MAX_NESTING) throw new IllegalArgumentException("SCSS nesting depth exceeded");
        int i = at;
        while (i < lines.size()) {
            String line = lines.get(i);
            if (line.startsWith("}")) return i + 1;
            int open = line.indexOf('{');
            if (open < 0) {
                if (declarations != null) declarations.add(line);
                else out.append(line).append('\n');
                i++;
                continue;
            }
            String selector = line.substring(0, open).trim();
            String rest = line.substring(open + 1).trim();
            String full = parent.isEmpty() ? selector
                    : selector.contains("&") ? selector.replace("&", parent)
                    : parent + " " + selector;
            List<String> own = new ArrayList<>();
            StringBuilder children = new StringBuilder();
            i++;
            if (rest.endsWith("}")) {
                if (rest.length() > 1) own.add(rest.substring(0, rest.length() - 1).trim());
            } else {
                if (!rest.isEmpty()) own.add(rest);
                i = rules(lines, i, full, children, own, depth + 1);
            }
            if (!own.isEmpty()) {
                out.append(full).append(" { ");
                for (String decl : own) {
                    if (decl.isEmpty()) continue;
                    out.append(decl.endsWith(";") || decl.endsWith("}") ? decl : decl + ";")
                            .append(' ');
                }
                out.append("}\n");
            }
            out.append(children);
        }
        return i;
    }
}
