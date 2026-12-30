package jodoo.core.module;

import jodoo.core.store.Json;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Record;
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
import java.util.Set;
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
    private static final Pattern ASSET_BUNDLE = Pattern.compile(
            "[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+");
    private static final Pattern CLASS_NAME = Pattern.compile(
            "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Map<String, AddonCode> CODE_CACHE = new ConcurrentHashMap<>();

    /**
     * One Odoo-style asset declaration: a bundle, a directive and a path or target.
     * Plain paths imply {@code append}; the path extension selects the kind.
     */
    public record Asset(String addon, String bundle, String directive, String path, String target) {
        public String kind() {
            if (path.endsWith(".css")) return "css";
            if (path.endsWith(".scss")) return "scss";
            if (path.endsWith(".js")) return "js";
            if (path.endsWith(".xml")) return "xml";
            return "";
        }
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
     * Returns the Odoo-style asset declarations of one addon. The {@code [assets]}
     * table maps a bundle name to an ordered list of paths (globs allowed) and
     * inline-table directives such as
     * {@code { directive = "include", path = "web.assets_common" }}.
     */
    public static List<Asset> assets(String addon) {
        if (!exists(addon)) return List.of();
        Map<String, String> kv = parseToml(text(addon, "manifest.toml"));
        List<Asset> out = new ArrayList<>();
        for (Map.Entry<String, String> e : kv.entrySet()) {
            if (!e.getKey().startsWith("assets.")) continue;
            String bundle = e.getKey().substring("assets.".length()).replace("\"", "");
            if (!ASSET_BUNDLE.matcher(bundle).matches())
                throw new IllegalArgumentException("invalid asset bundle: " + bundle);
            for (String entry : splitArray(e.getValue())) {
                if (entry.startsWith("{")) {
                    Map<String, String> spec = inlineTable(entry);
                    for (String key : spec.keySet())
                        if (!List.of("directive", "path", "target").contains(key))
                            throw new IllegalArgumentException("unknown asset directive field: " + key);
                    String path = spec.getOrDefault("path", "");
                    String directive = spec.getOrDefault("directive", "append");
                    if (path.isBlank() || directive.isBlank())
                        throw new IllegalArgumentException("asset directive requires a directive and path: " + entry);
                    out.add(new Asset(addon, bundle, directive, path,
                            spec.getOrDefault("target", "")));
                } else {
                    String path = unquote(entry);
                    if (path.isEmpty()) continue;
                    Asset plain = new Asset(addon, bundle, "append", path, "");
                    if (plain.kind().isEmpty())
                        throw new IllegalArgumentException("unsupported asset type: " + path);
                    out.add(plain);
                }
            }
        }
        return out;
    }

    /** Splits a TOML array (or inline table body) at top-level commas. */
    private static List<String> splitArray(String value) {
        String s = value.trim();
        if ((s.startsWith("[") && s.endsWith("]")) || (s.startsWith("{") && s.endsWith("}")))
            s = s.substring(1, s.length() - 1);
        List<String> out = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                current.append(c);
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') { quote = c; current.append(c); continue; }
            if (c == '[' || c == '{') depth++;
            else if (c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) {
                if (!current.toString().isBlank()) out.add(current.toString().trim());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        if (!current.toString().isBlank()) out.add(current.toString().trim());
        return out;
    }

    private static Map<String, String> inlineTable(String entry) {
        String s = entry.trim();
        if (s.startsWith("{") && s.endsWith("}")) s = s.substring(1, s.length() - 1);
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : splitArray(s)) {
            int eq = pair.indexOf('=');
            if (eq > 0) out.put(pair.substring(0, eq).trim(), unquote(pair.substring(eq + 1).trim()));
        }
        return out;
    }

    private static String unquote(String value) {
        String s = value.trim();
        if (s.length() < 2) return s;
        char quote = s.charAt(0);
        return (quote == '"' || quote == '\'') && s.charAt(s.length() - 1) == quote
                ? s.substring(1, s.length() - 1) : s;
    }

    /** Ordered test source and feature paths declared by one addon manifest, relative to the addon root. */
    public record TestPaths(List<String> java, List<String> js, List<String> features) {}

    /** Returns the declared Java, JavaScript and feature test paths of one addon. */
    public static TestPaths tests(String addon) {
        if (!exists(addon)) return new TestPaths(List.of(), List.of(), List.of());
        return parseTestDeclarations(addon, text(addon, "manifest.toml"));
    }

    /** Validates and parses the optional {@code [tests]} section of an addon manifest. */
    public static TestPaths parseTestDeclarations(String addon, String manifestText) {
        if (!NAME.matcher(addon).matches())
            throw new IllegalArgumentException("invalid addon name: " + addon);
        Map<String, String> kv = parseToml(manifestText);
        List<String> java = new ArrayList<>();
        List<String> js = new ArrayList<>();
        List<String> features = new ArrayList<>();
        for (Map.Entry<String, String> e : kv.entrySet()) {
            if (!e.getKey().startsWith("tests.")) continue;
            String kind = e.getKey().substring("tests.".length());
            if (!kind.equals("java") && !kind.equals("js") && !kind.equals("features"))
                throw new IllegalArgumentException("unknown test declaration: " + kind);
            for (String raw : splitArray(e.getValue())) {
                String path = unquote(raw);
                if (path.isEmpty()) continue;
                validateTestPath(addon, path, kind);
                if (kind.equals("java")) java.add(path);
                else if (kind.equals("js")) js.add(path);
                else features.add(path);
            }
        }
        return new TestPaths(List.copyOf(java), List.copyOf(js), List.copyOf(features));
    }

    private static void validateTestPath(String addon, String path, String kind) {
        String prefix;
        String suffix;
        String bodyRegex;
        switch (kind) {
            case "java" -> {
                prefix = "tests/java/";
                suffix = ".java";
                bodyRegex = "[A-Za-z0-9_/]+";
            }
            case "js" -> {
                prefix = "tests/js/";
                suffix = ".test.js";
                bodyRegex = "[A-Za-z0-9_./-]+";
            }
            case "features" -> {
                prefix = "tests/features/";
                suffix = ".feature";
                bodyRegex = "[A-Za-z0-9_./-]+";
            }
            default -> throw new IllegalArgumentException("unknown test declaration: " + kind);
        }
        if (path.startsWith("/") || path.contains("\\") || path.contains("..")
                || path.contains("//") || path.length() > 200
                || !path.startsWith(prefix) || !path.endsWith(suffix))
            throw new IllegalArgumentException("invalid addon test path: " + path);
        String body = path.substring(prefix.length(), path.length() - suffix.length());
        if (body.isEmpty() || body.startsWith("/") || body.endsWith("/")
                || !body.matches(bodyRegex))
            throw new IllegalArgumentException("invalid addon test path: " + path);
        URL url = AddonPackage.class.getResource(ROOT + addon);
        if (url != null && "file".equals(url.getProtocol())) {
            try {
                Path root = Path.of(url.toURI()).toRealPath();
                Path target = root.resolve(path);
                if (Files.exists(target) && !target.toRealPath().startsWith(root))
                    throw new IllegalArgumentException("addon test path escapes package: " + path);
            } catch (Exception e) {
                throw new IllegalArgumentException("invalid addon test path: " + path, e);
            }
        }
    }

    /** Discovered addons whose manifests are installable and whose dependencies resolve. */
    public static List<String> testAddons() {
        List<String> discovered = discover();
        Map<String, ModuleManifest> manifests = new LinkedHashMap<>();
        for (String name : discovered) manifests.put(name, manifest(name));
        return testAddonNames(discovered, manifests::get);
    }

    /** Deterministic test-addon filter over explicit manifest lookups. */
    public static List<String> testAddonNames(List<String> discovered,
            java.util.function.Function<String, ModuleManifest> manifestOf) {
        java.util.Set<String> known = new java.util.LinkedHashSet<>(discovered);
        List<String> out = new ArrayList<>();
        for (String name : discovered) {
            ModuleManifest m = manifestOf.apply(name);
            if (m == null || !m.installable) continue;
            boolean resolved = true;
            for (String dep : m.depends)
                if (!known.contains(dep)) { resolved = false; break; }
            if (resolved) out.add(name);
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

    /** Returns in-place model extension deltas contributed by one addon package. */
    public static List<AddonCode.ExtensionSpec> codeExtensions(String addon) {
        List<AddonCode.ExtensionSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.extensions());
        return out;
    }

    /** Returns named Java method layers contributed by one addon package. */
    public static List<AddonCode.MethodSpec> codeMethods(String addon) {
        List<AddonCode.MethodSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.methods());
        return out;
    }

    /**
     * Returns the explicit developer model classes of one addon: the
     * {@link AddonCode#modelClasses()} order followed by the manifest
     * {@code model_classes} order. Duplicate classes are rejected; no
     * classpath scanning is performed.
     */
    public static List<Class<? extends Record<?>>> modelClasses(String addon) {
        if (!exists(addon)) return List.of();
        List<Class<? extends Record<?>>> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) {
            List<Class<? extends Record<?>>> declared = impl.modelClasses();
            if (declared == null)
                throw new IllegalArgumentException("modelClasses() returned null for addon " + addon);
            for (Class<? extends Record<?>> type : declared) {
                if (type == null)
                    throw new IllegalArgumentException("null model class declared by addon " + addon);
                out.add(type);
            }
        }
        Map<String, String> kv = parseToml(text(addon, "manifest.toml"));
        for (String className : parseList(kv.getOrDefault("model_classes", "[]"))) {
            if (!CLASS_NAME.matcher(className).matches())
                throw new IllegalArgumentException("invalid addon model class: " + className);
            out.add(loadModelClass(className));
        }
        Set<Class<?>> seen = new java.util.HashSet<>();
        for (Class<? extends Record<?>> type : out)
            if (!seen.add(type))
                throw new IllegalArgumentException("duplicate model class in addon "
                        + addon + ": " + type.getName());
        return List.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Record<?>> loadModelClass(String className) {
        try {
            Class<?> type = Class.forName(className);
            if (type == Record.class || !Record.class.isAssignableFrom(type))
                throw new IllegalArgumentException("model class must extend Record: " + className);
            return (Class<? extends Record<?>>) type;
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("cannot load addon model class: " + className, e);
        } catch (LinkageError e) {
            throw new IllegalArgumentException("cannot initialize addon model class: " + className, e);
        }
    }

    /** Returns Java-defined HTTP controller routes contributed by one addon package. */
    public static List<AddonController> codeControllers(String addon) {
        List<AddonController> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) {
            out.addAll(impl.controllers());
            for (Class<? extends jodoo.core.http.Controller> cls : impl.controllerClasses())
                out.addAll(jodoo.core.http.ControllerRegistry.from(cls, addon));
        }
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

    /** Returns AI tools contributed by one addon package. */
    public static List<AiToolSpec> codeAiTools(String addon) {
        List<AiToolSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.aiTools());
        return out;
    }

    /** Returns AI model-provider factories contributed by one addon package. */
    public static List<AiProviderSpec> codeAiProviders(String addon) {
        List<AiProviderSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.aiProviders());
        return out;
    }

    /** Returns AI agent role declarations contributed by one addon package. */
    public static List<AiAgentSpec> codeAiRoles(String addon) {
        List<AiAgentSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.aiRoles());
        return out;
    }

    /** Returns AI agent skills contributed by one addon package. */
    public static List<AiSkillSpec> codeAiSkills(String addon) {
        List<AiSkillSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.aiSkills());
        return out;
    }

    /** Returns handoff channel adapters contributed by one addon package. */
    public static List<jodoo.core.meta.HandoffChannelSpec> codeHandoffChannels(String addon) {
        List<jodoo.core.meta.HandoffChannelSpec> out = new ArrayList<>();
        for (AddonCode impl : code(addon)) out.addAll(impl.handoffChannels());
        return out;
    }

    /** Returns the generation-scoped AI SPI table for installed addons in install order. */
    public static AiContributions aiContributions(Collection<String> addons) {
        List<AiToolSpec> tools = new ArrayList<>();
        List<AiProviderSpec> providers = new ArrayList<>();
        List<AiAgentSpec> roles = new ArrayList<>();
        List<AiSkillSpec> skills = new ArrayList<>();
        List<jodoo.core.meta.HandoffChannelSpec> channels = new ArrayList<>();
        for (String name : addons) {
            tools.addAll(codeAiTools(name));
            providers.addAll(codeAiProviders(name));
            roles.addAll(codeAiRoles(name));
            skills.addAll(codeAiSkills(name));
            channels.addAll(codeHandoffChannels(name));
        }
        return new AiContributions(tools, providers, roles, skills, channels);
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
            List<DataRow> out = new ArrayList<>();
            NodeList records = doc.getElementsByTagName("record");
            for (int i = 0; i < records.getLength(); i++) {
                Element rec = (Element) records.item(i);
                String xmlId = rec.getAttribute("id");
                String model = rec.getAttribute("model");
                boolean noupdate = inheritedNoupdate(rec) || flag(rec.getAttribute("noupdate"));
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

    /** Inherits noupdate from Odoo {@code <odoo>} and {@code <data>} ancestors. */
    private static boolean inheritedNoupdate(Element rec) {
        Node parent = rec.getParentNode();
        while (parent instanceof Element e) {
            if (flag(e.getAttribute("noupdate"))) return true;
            parent = parent.getParentNode();
        }
        return false;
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

    /**
     * Parses the flat key/value subset used by addon manifests, plus {@code [table]}
     * sections and multi-line arrays. Section keys are prefixed onto their keys,
     * so {@code [assets]} with {@code "web.assets_backend" = [...]} yields
     * {@code assets."web.assets_backend"}.
     */
    public static Map<String, String> parseToml(String content) {
        Map<String, String> out = new LinkedHashMap<>();
        String section = "";
        StringBuilder pending = new StringBuilder();
        for (String line : content.split("\\R")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (!pending.isEmpty()) {
                pending.append(' ').append(stripComment(s));
                if (balanced(pending.toString())) {
                    putLine(out, section, pending.toString());
                    pending.setLength(0);
                }
                continue;
            }
            if (s.startsWith("[") && s.endsWith("]")) {
                section = s.substring(1, s.length() - 1).trim();
                continue;
            }
            int eq = s.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("invalid manifest line: " + line);
            String value = stripComment(s.substring(eq + 1).trim());
            if (value.startsWith("[") && !balanced(value)) {
                pending.append(s.substring(0, eq + 1)).append(' ').append(value);
                continue;
            }
            putLine(out, section, s);
        }
        if (!pending.isEmpty()) throw new IllegalArgumentException("unterminated manifest array");
        return out;
    }

    private static void putLine(Map<String, String> out, String section, String line) {
        int eq = line.indexOf('=');
        if (eq <= 0) throw new IllegalArgumentException("invalid manifest line: " + line);
        String key = line.substring(0, eq).trim();
        String value = stripComment(line.substring(eq + 1).trim());
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2)
            value = value.substring(1, value.length() - 1);
        out.put(section.isEmpty() ? key : section + "." + key, value);
    }

    private static String stripComment(String s) {
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '"' || c == '\'') quote = c;
            else if (c == '#') return s.substring(0, i).trim();
        }
        return s;
    }

    private static boolean balanced(String s) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '"' || c == '\'') quote = c;
            else if (c == '[' || c == '{') depth++;
            else if (c == ']' || c == '}') depth--;
        }
        return depth == 0 && quote == 0;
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
