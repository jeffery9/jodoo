package jodoo.core.module;

import jodoo.core.store.Json;
import jodoo.core.meta.ModelDef;
import jodoo.core.ir.ServerActionHandler;
import jodoo.core.module.ModuleManifest.DataRow;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.InputStream;
import java.io.StringWriter;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Loads Odoo-style addon packages from the {@code addons/<name>/} classpath directory.
 *
 * <p>An addon package owns its {@code manifest.toml}, optional {@code models/*.json}
 * declarative contributions, {@code data/*.xml} initialization rows, optional
 * {@code controllers/*.json} declarative routes, compiled Java {@link AddonCode}
 * implementations, and {@code static/} browser assets. Package resources are always
 * resolved relative to the package directory, and installation goes through the
 * ordinary {@link ModuleManager} lifecycle.</p>
 */
public final class AddonPackage {
    public static final String ROOT = "/addons/";
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern ASSET_KEY = Pattern.compile(
            "^assets\\.(?:\"([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*)\"\\.)?"
                    + "(css|scss|js|xml|include)$");
    private static final Pattern CLASS_NAME = Pattern.compile(
            "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Map<String, AddonCode> CODE_CACHE = new ConcurrentHashMap<>();

    /** One browser asset contributed by an installed addon. */
    public record Asset(String addon, String kind, String path, String bundle) {
        public Asset(String addon, String kind, String path) { this(addon, kind, path, ""); }
    }

    /** One row of the Odoo-standard {@code security/ir.model.access.csv} file. */
    public record AccessRow(String id, String name, String modelRef, String groupRef,
                            boolean permRead, boolean permWrite,
                            boolean permCreate, boolean permUnlink) {}

    private AddonPackage() {}

    /** Parses Odoo-standard {@code security/ir.model.access.csv} rows for one addon. */
    public static List<AccessRow> accessCsv(String addon) {
        if (!exists(addon, "security/ir.model.access.csv")) return List.of();
        String content = text(addon, "security/ir.model.access.csv");
        if (!content.isEmpty() && content.charAt(0) == '\ufeff') content = content.substring(1);
        List<AccessRow> out = new ArrayList<>();
        String[] lines = content.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] cols = line.split(",", -1);
            if (i == 0 && cols[0].trim().equalsIgnoreCase("id")) continue;
            if (cols.length < 8)
                throw new IllegalStateException("invalid access CSV row in " + addon + ": " + line);
            out.add(new AccessRow(cols[0].trim(), cols[1].trim(), cols[2].trim(),
                    cols[3].trim(), flag(cols[4]), flag(cols[5]),
                    flag(cols[6]), flag(cols[7])));
        }
        return out;
    }

    private static boolean flag(String raw) {
        String s = raw.trim();
        return "1".equals(s) || "true".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s);
    }

    /** Lists translation catalog files under {@code i18n/} in deterministic order. */
    public static List<String> translations(String addon) {
        URL url = AddonPackage.class.getResource(ROOT + addon + "/i18n");
        List<String> out = new ArrayList<>();
        if (url != null && "file".equals(url.getProtocol())) {
            try {
                Path dir = Path.of(url.toURI());
                if (Files.isDirectory(dir)) {
                    try (var stream = Files.list(dir)) {
                        for (Path p : stream.toList()) {
                            String name = p.getFileName().toString();
                            if (name.endsWith(".po") || name.endsWith(".pot"))
                                out.add("i18n/" + name);
                        }
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("cannot scan i18n directory for " + addon, e);
            }
        } else if (exists(addon, "i18n/" + addon + ".pot")) {
            out.add("i18n/" + addon + ".pot");
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    /** Returns true if the addon declares a manifest on the classpath. */
    public static boolean exists(String addon) {
        return exists(addon, "manifest.toml");
    }

    public static boolean exists(String addon, String relativePath) {
        String path = resource(addon, relativePath);
        try (InputStream in = AddonPackage.class.getResourceAsStream(path)) {
            return in != null;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** Reads a UTF-8 resource inside an addon package. */
    public static String text(String addon, String relativePath) {
        return new String(bytes(addon, relativePath), StandardCharsets.UTF_8);
    }

    /** Reads raw bytes of a resource inside an addon package (for icons and binary assets). */
    public static byte[] bytes(String addon, String relativePath) {
        String path = resource(addon, relativePath);
        try (InputStream in = AddonPackage.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing addon resource: " + path);
            return in.readAllBytes();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read addon resource: " + path, e);
        }
    }

    /** Discovers addon names in deterministic order from the classpath addons directory. */
    public static List<String> discover() {
        URL url = AddonPackage.class.getResource("/addons");
        if (url != null && "file".equals(url.getProtocol())) {
            try {
                Path dir = Path.of(url.toURI());
                if (Files.isDirectory(dir)) {
                    List<String> out = new ArrayList<>();
                    try (var stream = Files.list(dir)) {
                        for (Path p : stream.toList()) {
                            String name = p.getFileName().toString();
                            if (NAME.matcher(name).matches()
                                    && Files.isRegularFile(p.resolve("manifest.toml")))
                                out.add(name);
                        }
                    }
                    out.sort(Comparator.naturalOrder());
                    return out;
                }
            } catch (Exception e) {
                throw new IllegalStateException("cannot scan addons directory", e);
            }
        }
        // Fallback for packaged classpaths: an explicit index of addon names.
        try (InputStream in = AddonPackage.class.getResourceAsStream("/addons/index.txt")) {
            if (in == null) return List.of();
            List<String> out = new ArrayList<>();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                String name = line.trim();
                if (NAME.matcher(name).matches()) out.add(name);
            }
            out.sort(Comparator.naturalOrder());
            return out;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read addons index", e);
        }
    }

    /** Builds the declarative manifest of one addon package. */
    public static ModuleManifest manifest(String addon) {
        Map<String, String> kv = parseToml(text(addon, "manifest.toml"));
        String name = required(kv, "name");
        if (!name.equals(addon))
            throw new IllegalStateException("addon manifest name mismatch: " + addon + " vs " + name);
        ModuleManifest.Builder b = ModuleManifest.builder(name)
                .version(required(kv, "version"))
                .summary(kv.getOrDefault("summary", ""))
                .shortDesc(kv.getOrDefault("short_desc", ""))
                .description(kv.getOrDefault("description", ""))
                .author(kv.getOrDefault("author", ""))
                .license(kv.getOrDefault("license", "AGPL-3"))
                .category(kv.getOrDefault("category", ""))
                .application(Boolean.parseBoolean(kv.getOrDefault("application", "false")))
                .installable(!"false".equalsIgnoreCase(kv.getOrDefault("installable", "true")))
                .sequence(Integer.parseInt(kv.getOrDefault("sequence", "100").trim()))
                .icon(kv.getOrDefault("icon", ""))
                .autoInstall(Boolean.parseBoolean(kv.getOrDefault("auto_install", "false")))
                .depends(parseList(kv.getOrDefault("depends", "[]")))
                .excludes(parseList(kv.getOrDefault("excludes", "[]")))
                .codeClasses(parseList(kv.getOrDefault("code", "[]")));
        for (String file : parseList(kv.getOrDefault("models", "[]")))
            b.models(modelSpecs(addon, file));
        for (String file : parseList(kv.getOrDefault("data", "[]")))
            b.data(parseXmlData(ROOT + addon + "/", file, addon));
        for (String file : parseList(kv.getOrDefault("demo", "[]")))
            b.demo(parseXmlData(ROOT + addon + "/", file, addon));
        return b.build();
    }

    /** Registers every discovered addon package without activating any of them. */
    public static void registerAll(ModuleManager modules) {
        for (String name : discover()) {
            try {
                modules.manifest(name);
            } catch (IllegalArgumentException notRegistered) {
                modules.register(manifest(name));
            }
        }
    }

    /** Registers every discovered addon package, then installs all auto_install modules. */
    public static List<String> installAuto(ModuleManager modules) {
        registerAll(modules);
        return modules.installAuto();
    }

    /**
     * Returns the browser assets declared by one installed addon. Odoo-style
     * bundle keys ({@code assets."web.assets_backend".js}) carry their bundle;
     * flat keys ({@code assets.js}) belong to the default backend bundle and are
     * assigned by {@code AssetPipeline}. {@code include} names a child bundle.
     */
    public static List<Asset> assets(String addon) {
        if (!exists(addon)) return List.of();
        Map<String, String> kv = parseToml(text(addon, "manifest.toml"));
        java.util.LinkedHashSet<String> bundles = new java.util.LinkedHashSet<>();
        bundles.add("");
        for (String key : kv.keySet()) {
            java.util.regex.Matcher m = ASSET_KEY.matcher(key);
            if (m.matches()) bundles.add(m.group(1) == null ? "" : m.group(1));
        }
        List<Asset> out = new ArrayList<>();
        for (String bundle : bundles)
            for (String kind : List.of("css", "scss", "js", "xml", "include")) {
                String key = bundle.isEmpty() ? "assets." + kind
                        : "assets.\"" + bundle + "\"" + "." + kind;
                for (String file : parseList(kv.getOrDefault(key, "[]")))
                    out.add(new Asset(addon, kind, file, bundle));
            }
        return out;
    }

    /**
     * Expands a manifest asset glob inside an addon's {@code static/} tree in
     * sorted order. Exact paths pass through; {@code *} and {@code **} are the
     * only wildcards. Packaged (non-file) classpaths yield no matches.
     */
    public static List<String> expandStatic(String addon, String pattern, String kind) {
        if (pattern == null || !pattern.startsWith("static/") || pattern.contains(".."))
            return List.of();
        if (!pattern.contains("*")) return List.of(pattern);
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*') {
                if (i + 1 < pattern.length() && pattern.charAt(i + 1) == '*') {
                    regex.append(".*");
                    i++;
                } else regex.append("[^/]*");
            } else regex.append(java.util.regex.Pattern.quote(String.valueOf(c)));
        }
        URL url = AddonPackage.class.getResource(ROOT + addon);
        if (url == null || !"file".equals(url.getProtocol())) return List.of();
        try {
            Path root = Path.of(url.toURI());
            List<String> out = new ArrayList<>();
            try (var stream = Files.walk(root)) {
                for (Path p : stream.filter(Files::isRegularFile).toList()) {
                    String relative = root.relativize(p).toString().replace(java.io.File.separatorChar, '/');
                    if (relative.matches(regex.toString()) && relative.endsWith("." + kind)) out.add(relative);
                }
            }
            out.sort(Comparator.naturalOrder());
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("cannot expand asset glob of " + addon, e);
        }
    }

    /** Loads the Java business-logic implementations declared by one addon package. */
    public static List<AddonCode> code(String addon) {
        if (!exists(addon)) return List.of();
        Map<String, String> kv = parseToml(text(addon, "manifest.toml"));
        List<AddonCode> out = new ArrayList<>();
        for (String className : parseList(kv.getOrDefault("code", "[]"))) {
            if (!CLASS_NAME.matcher(className).matches())
                throw new IllegalStateException("invalid addon code class: " + className);
            AddonCode impl = CODE_CACHE.computeIfAbsent(className, AddonPackage::loadCode);
            if (!addon.equals(impl.addon()))
                throw new IllegalStateException("addon code declaration mismatch: " + className
                        + " belongs to " + impl.addon() + ", declared in " + addon);
            out.add(impl);
        }
        return out;
    }

    private static AddonCode loadCode(String className) {
        try {
            Class<?> type = Class.forName(className);
            if (!AddonCode.class.isAssignableFrom(type))
                throw new IllegalStateException("addon code class does not implement AddonCode: " + className);
            return (AddonCode) type.getDeclaredConstructor().newInstance();
        } catch (IllegalStateException e) {
            throw e;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot load addon code class: " + className, e);
        }
    }

    /** Returns Java-defined model contributions of one addon package. */
    public static List<AddonCode.ModelSpec> codeModels(String addon) {
        List<AddonCode.ModelSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.models());
        return out;
    }

    /** Returns named Java method layers contributed by one addon package. */
    public static List<AddonCode.MethodSpec> codeMethods(String addon) {
        List<AddonCode.MethodSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.methods());
        return out;
    }

    /** Returns Java-defined HTTP controller routes contributed by one addon package. */
    public static List<AddonController> codeControllers(String addon) {
        List<AddonController> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.controllers());
        return out;
    }

    /** Returns compiled Java server action handlers contributed by one addon package. */
    public static List<ServerActionSpec> codeServerActions(String addon) {
        List<ServerActionSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.serverActions());
        return out;
    }

    /** Returns the merged compiled handler map for installed addons in install order. */
    public static Map<String, ServerActionHandler> serverActionHandlers(Collection<String> addons) {
        Map<String, ServerActionHandler> out = new LinkedHashMap<>();
        for (String name : addons)
            for (ServerActionSpec spec : codeServerActions(name)) {
                if (out.containsKey(spec.name()))
                    throw new IllegalStateException("duplicate server action handler: " + spec.name());
                out.put(spec.name(), spec.handler());
            }
        return out;
    }

    /** Returns HTTP controller routes declared by one addon package, code routes first. */
    @SuppressWarnings("unchecked")
    public static List<AddonController> controllers(String addon) {
        if (!exists(addon)) return List.of();
        Map<String, String> kv = parseToml(text(addon, "manifest.toml"));
        List<AddonController> out = new ArrayList<>(codeControllers(addon));
        for (String file : parseList(kv.getOrDefault("controllers", "[]"))) {
            Object parsed = Json.parse(text(addon, file));
            if (!(parsed instanceof List<?> list))
                throw new IllegalStateException("invalid controller file: " + file);
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m))
                    throw new IllegalStateException("controller route must be an object: " + file);
                out.add(AddonController.fromMap(addon, (Map<String, Object>) m));
            }
        }
        return out;
    }

    /** Returns asset descriptors for all installed addons in module install order. */
    public static List<Map<String, Object>> assetsForInstalled(ModuleManager modules) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String name : modules.installed()) {
            for (Asset asset : assets(name)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("addon", asset.addon());
                row.put("kind", asset.kind());
                row.put("path", "/web/addons/" + asset.addon() + "/" + asset.path());
                out.add(row);
            }
        }
        return out;
    }

    /** Parses a JSON array of declarative model specifications using ModuleSpec. */
    private static List<ModelDef> modelSpecs(String addon, String relativePath) {
        Object parsed = Json.parse(text(addon, relativePath));
        List<Object> specs = new ArrayList<>();
        if (parsed instanceof List<?> list) {
            specs.addAll(list);
        } else if (parsed instanceof Map<?, ?> map && map.get("models") instanceof List<?> list) {
            specs.addAll(list);
        } else {
            throw new IllegalStateException("invalid model spec file: " + relativePath);
        }
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("name", addon);
        bundle.put("models", specs);
        return ModuleSpec.fromMap(bundle).models;
    }

    private static String resource(String addon, String relativePath) {
        if (addon == null || !NAME.matcher(addon).matches())
            throw new IllegalArgumentException("invalid addon name: " + addon);
        if (relativePath == null || relativePath.isBlank() || relativePath.startsWith("/")
                || relativePath.contains("..") || relativePath.contains("\\"))
            throw new IllegalArgumentException("invalid addon resource path: " + relativePath);
        return ROOT + addon + "/" + relativePath;
    }

    /** Parses Odoo-style {@code <record id="..." model="..."><field name="...">} XML data. */
    public static List<DataRow> parseXmlData(String basePath, String relativePath) {
        return parseXmlData(basePath, relativePath, null);
    }

    /** Parses XML data, resolving {@code ref="module.xmlid"} into {@link DataRow} xml references. */
    public static List<DataRow> parseXmlData(String basePath, String relativePath, String module) {
        String path = basePath + relativePath;
        try (InputStream in = AddonPackage.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing addon data: " + path);
            Document doc = secureFactory().newDocumentBuilder().parse(in);
            boolean rootNoupdate = flag(doc.getDocumentElement().getAttribute("noupdate"));
            List<DataRow> out = new ArrayList<>();
            NodeList records = doc.getElementsByTagName("record");
            for (int i = 0; i < records.getLength(); i++) {
                Element rec = (Element) records.item(i);
                String xmlId = rec.getAttribute("id");
                String model = rec.getAttribute("model");
                boolean noupdate = rootNoupdate || flag(rec.getAttribute("noupdate"));
                Map<String, Object> values = new LinkedHashMap<>();
                for (Element field : directChildren(rec, "field")) {
                    String ref = field.getAttribute("ref");
                    if (!ref.isBlank()) {
                        String complete = ref.startsWith(".") && module != null ? module + ref
                                : !ref.contains(".") && module != null ? module + "." + ref : ref;
                        values.put(field.getAttribute("name"), new ModuleManifest.XmlRef(complete));
                    } else {
                        values.put(field.getAttribute("name"), fieldValue(field));
                    }
                }
                out.add(new DataRow(xmlId.isBlank() ? null : xmlId, model, values, noupdate));
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("cannot parse addon data: " + path, e);
        }
    }

    private static List<Element> directChildren(Element parent, String tag) {
        List<Element> out = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && tag.equals(n.getNodeName()))
                out.add((Element) n);
        }
        return out;
    }

    private static Object fieldValue(Element field) throws Exception {
        NodeList children = field.getChildNodes();
        for (int k = 0; k < children.getLength(); k++) {
            if (children.item(k).getNodeType() == Node.ELEMENT_NODE) {
                TransformerFactory tf = TransformerFactory.newInstance();
                tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                Transformer t = tf.newTransformer();
                t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
                StringWriter sw = new StringWriter();
                t.transform(new DOMSource(field), new StreamResult(sw));
                String xml = sw.toString().trim();
                int open = xml.indexOf('>');
                int close = xml.lastIndexOf("</");
                return open >= 0 && close > open ? xml.substring(open + 1, close).trim() : xml;
            }
        }
        return field.getTextContent().trim();
    }

    private static DocumentBuilderFactory secureFactory() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        return f;
    }

    /** Minimal flat TOML subset: {@code key = string | boolean | [list]}. */
    public static Map<String, String> parseToml(String content) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : content.split("\\R")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int eq = s.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("invalid manifest line: " + line);
            String key = s.substring(0, eq).trim();
            String value = s.substring(eq + 1).trim();
            if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2)
                value = value.substring(1, value.length() - 1);
            out.put(key, value);
        }
        return out;
    }

    public static List<String> parseList(String value) {
        List<String> out = new ArrayList<>();
        String s = value.trim();
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        for (String part : s.split(",")) {
            String p = part.trim();
            if (p.startsWith("\"") && p.endsWith("\"")) p = p.substring(1, p.length() - 1);
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    public static String required(Map<String, String> kv, String key) {
        String v = kv.get(key);
        if (v == null || v.isBlank()) throw new IllegalStateException("missing manifest key: " + key);
        return v;
    }
}
