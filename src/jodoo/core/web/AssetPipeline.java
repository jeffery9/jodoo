package jodoo.core.web;

import jodoo.core.ir.IrDefs;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Odoo-style server-side QWeb asset pipeline. Installed addons declare named
 * bundles in the {@code [assets]} table of {@code manifest.toml}: each bundle maps
 * to an ordered list of {@code static/} paths, with inline tables for the seven
 * directives. Legacy {@code data/assets.xml} {@code <template id="web.assets_backend">}
 * children remain a fallback for addons without a manifest declaration for a
 * bundle. Bundles are resolved in installed-addon order, content-addressed with a
 * SHA-256 version, and served through strict whitelisted URLs; no external URL or
 * path traversal is allowed.
 *
 * <p>Ordering is purely declarative: module dependency level, manifest declaration
 * order, then {@code ir.asset.sequence}. The bundler never builds a dependency
 * graph from JavaScript sources; module dependencies are resolved by the browser
 * loader / native ES modules.</p>
 */
public final class AssetPipeline {
    public static final String ASSET_FILE = "data/assets.xml";
    public static final String BACKEND = "web.assets_backend";
    public static final String QWEB_ROUTE = "/web/webclient/qweb/";
    private static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");
    private static final Pattern VERSION = Pattern.compile("^[a-f0-9]{16}$");
    private static final Pattern ADDON = Pattern.compile("^[a-z][a-z0-9_]*$");
    private static final Pattern RESOURCE = Pattern.compile("^[A-Za-z0-9_./-]+$");
    private static final Pattern MODULE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_./-]*$");
    private static final int MAX_MODULES = 2048;
    private static final int MAX_DEPTH = 64;
    private static final java.util.Map<String, String> SOURCES = new java.util.concurrent.ConcurrentHashMap<>();

    private AssetPipeline() {}

    public record Asset(String kind, String addon, String resource) {
        public String url() { return "/web/addons/" + addon + "/" + resource; }
    }

    public record ModuleEntry(String name, List<String> deps, String resource) {
        public Map<String, Object> descriptor() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("deps", deps);
            out.put("resource", resource);
            return out;
        }
    }

    public record ModuleManifest(String bundle, List<ModuleEntry> modules, List<String> order) {
        public Map<String, Object> descriptor() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("bundle", bundle);
            out.put("modules", modules.stream().map(ModuleEntry::descriptor).toList());
            out.put("order", order);
            return out;
        }
    }

    public record Bundle(String name, String version, List<Asset> assets, ModuleManifest manifest) {
        public List<String> css() {
            return assets.stream()
                    .filter(a -> "css".equals(a.kind()) || "scss".equals(a.kind()))
                    .map(Asset::url).toList();
        }
        public List<String> js() {
            return assets.stream().filter(a -> "js".equals(a.kind())).map(Asset::url).toList();
        }
        /** QWeb template documents declared by installed addon manifests. */
        public List<String> xml() {
            return assets.stream().filter(a -> "xml".equals(a.kind())).map(Asset::url).toList();
        }
        /** Returns the manifest index of a declared asset, or -1 when absent. */
        public int indexOf(String addon, String resource, String kind) {
            for (int i = 0; i < assets.size(); i++) {
                Asset a = assets.get(i);
                if (a.addon().equals(addon) && a.resource().equals(resource) && a.kind().equals(kind))
                    return i;
            }
            return -1;
        }
        public Map<String, Object> descriptor() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("version", version);
            out.put("css", css());
            out.put("js", js());
            out.put("xml", xml());
            out.put("files", files());
            out.put("qweb", qwebUrl());
            out.put("compiled", compiledUrls());
            out.put("modules", manifest.descriptor());
            return out;
        }
        /** Versioned-route index of every asset, so descriptor lists can be resolved. */
        public List<Map<String, Object>> files() {
            List<Map<String, Object>> out = new ArrayList<>();
            for (int i = 0; i < assets.size(); i++) {
                Asset a = assets.get(i);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("index", i);
                row.put("kind", a.kind());
                row.put("url", a.url());
                row.put("route", "/web/assets/" + name + "/" + version + "/" + i + "."
                        + ("scss".equals(a.kind()) ? "css" : a.kind()));
                out.add(row);
            }
            return out;
        }
        /** Content-addressed URLs of the merged and minified js/css bundles. */
        public Map<String, Object> compiledUrls() {
            Map<String, Object> out = new LinkedHashMap<>();
            for (String kind : List.of("css", "js"))
                out.put(kind, "/web/assets/" + name + "/" + version + "/compiled." + kind);
            return out;
        }
        /** XML templates are concatenated without minification by the qweb controller. */
        public String qwebUrl() { return QWEB_ROUTE + version; }
        public String tags() {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < assets.size(); i++) {
                Asset a = assets.get(i);
                if ("xml".equals(a.kind())) continue;
                boolean style = "css".equals(a.kind()) || "scss".equals(a.kind());
                String url = "/web/assets/" + name + "/" + version + "/"
                        + i + "." + (style ? "css" : "js");
                if (style) {
                    out.append("<link rel=\"stylesheet\" href=\"").append(url).append("\">\n");
                } else {
                    out.append("<script type=\"module\" src=\"").append(url).append("\"></script>\n");
                }
            }
            return out.toString();
        }
    }

    /**
     * Returns every asset declared by installed addon manifests, in install order.
     * Addons extend client components from arbitrary static paths, so the backend
     * bundle must discover them instead of relying on hardcoded module lists.
     */
    public static List<Asset> addonManifestAssets(ModuleManager modules) {
        return addonManifestAssets(modules, BACKEND);
    }

    /** Manifest assets declared for one bundle, expanded and validated in install order. */
    public static List<Asset> addonManifestAssets(ModuleManager modules, String bundle) {
        List<Asset> out = new ArrayList<>();
        for (String addon : modules.installed()) {
            for (AddonPackage.Asset declared : manifestBundleAssets(addon, bundle)) {
                if ("include".equals(declared.directive())) continue;
                for (String path : AddonPackage.expandStatic(addon, declared.path(),
                        declared.kind())) {
                    Asset asset = validateAsset(addon, declared.kind(),
                            "/web/addons/" + addon + "/" + path);
                    if (!out.contains(asset)) out.add(asset);
                }
            }
        }
        return out;
    }

    /** Descriptors of manifest-declared css/js assets that are part of the backend bundle. */
    public static List<Map<String, Object>> addonAssetDescriptors(ModuleManager modules) {
        return addonAssetDescriptors(modules, List.of());
    }

    /** Like {@link #addonAssetDescriptors(ModuleManager)}, including collected ir.asset records. */
    public static List<Map<String, Object>> addonAssetDescriptors(ModuleManager modules,
                                                                  List<Directive> records) {
        Bundle bundle = resolve(modules, BACKEND, records);
        List<Asset> declared = addonManifestAssets(modules);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < bundle.assets().size(); i++) {
            Asset a = bundle.assets().get(i);
            // The web shell loads its own bundle through index.html; descriptors
            // are for other installed addons' contributions only.
            if (!declared.contains(a) || WebBackend.NAME.equals(a.addon())
                    || "xml".equals(a.kind()) || "scss".equals(a.kind())) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("addon", a.addon());
            row.put("kind", a.kind());
            row.put("path", a.url());
            row.put("index", i);
            out.add(row);
        }
        return out;
    }

    private static String moduleName(String addon, Asset asset) {
        String slug = asset.resource().replaceFirst("^static/", "")
                .replaceAll("\\.(js|css)$", "").replaceAll("[^A-Za-z0-9_-]", "_");
        if (slug.isEmpty() || !slug.matches("^[A-Za-z_].*")) slug = "_" + slug;
        return addon + ".app." + slug;
    }

    /**
     * Odoo ir.asset directive applied to one bundle's declared file queue.
     * {@code level} encodes the module dependency level: manifest declarations
     * use their addon's install index, ir.asset records come last.
     */
    public record Directive(String bundle, String directive, String path, String target,
                            int sequence, boolean active, int level) {
        public Directive(String bundle, String directive, String path, String target,
                         int sequence, boolean active) {
            this(bundle, directive, path, target, sequence, active, 1_000_000);
        }
        public Map<String, Object> descriptor() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("bundle", bundle);
            out.put("directive", directive);
            out.put("path", path);
            out.put("target", target);
            out.put("sequence", sequence);
            out.put("active", active);
            return out;
        }
    }

    private static String attribute(Element el, String name, String fallback) {
        String value = el.getAttribute(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static int sequence(Element el) {
        String raw = attribute(el, "sequence", "10");
        if (!raw.matches("-?[0-9]{1,9}"))
            throw new IllegalArgumentException("invalid asset sequence: " + raw);
        return Integer.parseInt(raw);
    }

    private static boolean active(Element el) {
        return !"false".equalsIgnoreCase(attribute(el, "active", "true"));
    }

    private static String kindOf(String path) {
        if (path.endsWith(".css")) return "css";
        if (path.endsWith(".scss")) return "scss";
        if (path.endsWith(".js")) return "js";
        if (path.endsWith(".xml")) return "xml";
        throw new IllegalArgumentException("unsupported asset type: " + path);
    }

    private static Asset assetOf(String url) {
        String prefix = "/web/addons/";
        if (!url.startsWith(prefix)) throw new IllegalArgumentException("invalid asset path: " + url);
        int slash = url.indexOf('/', prefix.length());
        if (slash < 0) throw new IllegalArgumentException("invalid asset path: " + url);
        return validateAsset(url.substring(prefix.length(), slash), kindOf(url), url);
    }

    /** Reads manifest asset bundles and XML declarations as an Odoo ir.asset queue. */
    private static List<Directive> declaredDirectives(ModuleManager modules, String bundle) {
        List<Directive> out = new ArrayList<>();
        List<String> installed = modules.installed();
        Map<String, Integer> depths = dependencyDepths(modules, installed);
        for (String addon : installed) {
            int level = depths.get(addon);
            List<AddonPackage.Asset> declared = manifestBundleAssets(addon, bundle);
            if (!declared.isEmpty()) {
                for (AddonPackage.Asset d : declared)
                    out.addAll(manifestDirectives(addon, bundle, d, level));
                continue;
            }
            out.addAll(xmlDirectives(addon, bundle, level));
        }
        return out;
    }

    /** Manifest declarations of one bundle from the addon's {@code [assets]} table. */
    private static List<AddonPackage.Asset> manifestBundleAssets(String addon, String bundle) {
        return AddonPackage.assets(addon).stream()
                .filter(a -> bundle.equals(a.bundle()))
                .toList();
    }

    /**
     * Converts one manifest entry into Odoo ir.asset directives. Plain paths are
     * {@code append}; inline tables may use any of the seven directives. A glob
     * expands to one directive per static resource, in sorted order.
     */
    private static List<Directive> manifestDirectives(String addon, String bundle,
                                                       AddonPackage.Asset d, int level) {
        String directive = d.directive();
        if (!IrDefs.ASSET_DIRECTIVES.contains(directive))
            throw new IllegalArgumentException("unknown asset directive: " + directive);
        if ("include".equals(directive)) {
            String child = d.path().trim();
            if (!NAME.matcher(child).matches() || child.equals(bundle))
                throw new IllegalArgumentException("invalid included asset bundle: " + child);
            return List.of(new Directive(bundle, directive, child, "", 0, true, level));
        }
        String target = d.target().isEmpty() ? "" : assetOf(addonResource(addon, d.target())).url();
        List<Directive> out = new ArrayList<>();
        for (String path : AddonPackage.expandStatic(addon, d.path(), d.kind())) {
            Asset asset = validateAsset(addon, d.kind(), "/web/addons/" + addon + "/" + path);
            out.add(new Directive(bundle, directive, asset.url(), target, 0, true, level));
        }
        return out;
    }

    /** Legacy data/assets.xml declarations for an addon without an {@code [assets]} declaration. */
    private static List<Directive> xmlDirectives(String addon, String bundle, int level) {
        List<Directive> out = new ArrayList<>();
        if (!AddonPackage.exists(addon, ASSET_FILE)) return out;
        try {
            Document doc = parse(AddonPackage.text(addon, ASSET_FILE));
            NodeList templates = doc.getElementsByTagName("template");
            for (int i = 0; i < templates.getLength(); i++) {
                Element t = (Element) templates.item(i);
                String id = t.getAttribute("id").isEmpty() ? t.getAttribute("t-name") : t.getAttribute("id");
                if (!bundle.equals(id)) continue;
                NodeList children = t.getChildNodes();
                for (int j = 0; j < children.getLength(); j++) {
                    if (!(children.item(j) instanceof Element el)) continue;
                    String tag = el.getTagName();
                    String ref = "link".equals(tag) ? el.getAttribute("href")
                            : "script".equals(tag) ? el.getAttribute("src")
                            : "asset".equals(tag) ? el.getAttribute("path") : null;
                    if (ref == null || ref.isBlank()) continue;
                    if ("link".equals(tag) && !"stylesheet".equals(el.getAttribute("rel")))
                        throw new IllegalArgumentException("only stylesheet links are allowed: " + ref);
                    String directive = attribute(el, "directive", "append");
                    if (!IrDefs.ASSET_DIRECTIVES.contains(directive))
                        throw new IllegalArgumentException("unknown asset directive: " + directive);
                    String path;
                    String target = "";
                    if ("include".equals(directive)) {
                        path = ref.trim();
                        if (!NAME.matcher(path).matches() || path.equals(bundle))
                            throw new IllegalArgumentException("invalid included asset bundle: " + path);
                    } else {
                        Asset asset = validateAsset(addon, kindOf(ref), ref);
                        path = asset.url();
                        String raw = attribute(el, "target", "");
                        if (!raw.isEmpty()) target = assetOf(addonResource(addon, raw)).url();
                    }
                    out.add(new Directive(bundle, directive, path, target, 0, active(el), level));
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("cannot parse assets of " + addon, e);
        }
        return out;
    }

    private static Map<String, Integer> dependencyDepths(ModuleManager modules,
                                                         List<String> installed) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String addon : installed) {
            int depth = 0;
            try {
                for (String dep : modules.manifest(addon).depends)
                    depth = Math.max(depth, out.getOrDefault(dep, 0) + 1);
            } catch (IllegalArgumentException unknown) {
                depth = 0;
            }
            out.put(addon, depth);
        }
        return out;
    }

    private static int maxDepth(Map<String, Integer> depths) {
        return depths.values().stream().mapToInt(Integer::intValue).max().orElse(0);
    }

    /** XML targets may be declared relative to their addon, like Odoo asset paths. */
    private static String addonResource(String addon, String target) {
        return target.startsWith("/web/addons/") ? target : "/web/addons/" + addon + "/" + target;
    }

    /**
     * Applies Odoo's seven asset directives in declarative order: module dependency
     * level, manifest declaration order, then {@code ir.asset.sequence}. JavaScript
     * sources are never parsed for dependencies; the browser loader resolves those.
     */
    private static List<Asset> order(ModuleManager modules, String bundle, List<Directive> queue) {
        java.util.Set<String> stack = new java.util.LinkedHashSet<>();
        stack.add(bundle);
        List<String> files = new ArrayList<>();
        apply(modules, bundle, queue, files, stack, 0);
        List<Asset> out = new ArrayList<>();
        for (String path : files) {
            Asset asset = assetOf(path);
            if (!out.contains(asset)) out.add(asset);
        }
        return out;
    }

    private static void apply(ModuleManager modules, String bundle, List<Directive> queue,
                              List<String> files, java.util.Set<String> stack, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("asset include depth exceeded: " + bundle);
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) indices.add(i);
        indices.sort(java.util.Comparator
                .comparingInt((Integer i) -> queue.get(i).level())
                .thenComparingInt(i -> queue.get(i).level() >= 1_000_000
                        ? queue.get(i).sequence() : 0)
                .thenComparingInt(i -> i));
        for (int idx : indices) {
            Directive d = queue.get(idx);
            if (!d.active() || !bundle.equals(d.bundle())) continue;
            switch (d.directive()) {
                case "append" -> files.add(d.path());
                case "prepend" -> files.add(0, d.path());
                case "include" -> {
                    String child = d.path();
                    if (!NAME.matcher(child).matches() || child.equals(bundle))
                        throw new IllegalArgumentException("invalid included asset bundle: " + child);
                    if (!stack.add(child))
                        throw new IllegalArgumentException("circular asset include: " + child);
                    apply(modules, child, declaredDirectives(modules, child), files, stack, depth + 1);
                    stack.remove(child);
                }
                case "before", "after" -> {
                    int at = target(files, d);
                    files.add("before".equals(d.directive()) ? at : at + 1, d.path());
                }
                case "remove" -> files.remove(target(files, d));
                case "replace" -> files.set(target(files, d), d.path());
                default -> throw new IllegalArgumentException("unknown asset directive: " + d.directive());
            }
        }
    }

    /** Odoo rejects targets that were not declared in an upper manifest or lower sequence. */
    private static int target(List<String> files, Directive d) {
        String path = d.target().isEmpty() ? d.path() : d.target();
        int at = files.indexOf(path);
        if (at < 0) throw new IllegalArgumentException("unknown asset target: " + path
                + "; it must come from an upper manifest or a lower sequence");
        return at;
    }

    /** Resolves all declared assets of {@code bundle} across installed addons. */
    public static Bundle resolve(ModuleManager modules, String bundle) {
        return resolve(modules, bundle, List.of());
    }

    /** Resolves a bundle including its collected {@code ir.asset} records. */
    public static Bundle resolve(ModuleManager modules, String bundle, List<Directive> records) {
        if (bundle == null || !NAME.matcher(bundle).matches())
            throw new IllegalArgumentException("invalid asset bundle: " + bundle);
        List<Directive> queue = new ArrayList<>(declaredDirectives(modules, bundle));
        for (Directive d : records == null ? List.<Directive>of() : records)
            if (bundle.equals(d.bundle()) && d.active()) queue.add(d);
        List<Asset> assets = order(modules, bundle, queue);
        return new Bundle(bundle, version(assets), List.copyOf(assets),
                moduleManifest(modules, bundle, assets));
    }

    /**
     * Validates the declared {@code data-module} / {@code data-deps} attributes of
     * {@code assets.xml} as an addon-scoped module manifest: duplicate names,
     * unknown dependencies, cycles and declaration order that violates dependency
     * order are all rejected with module names.
     */
    public static ModuleManifest moduleManifest(ModuleManager modules, String bundle) {
        return moduleManifest(modules, bundle, null);
    }

    /** Like {@link #moduleManifest(ModuleManager, String)}, restricted to resolved assets. */
    public static ModuleManifest moduleManifest(ModuleManager modules, String bundle,
                                                 List<Asset> present) {
        if (bundle == null || !NAME.matcher(bundle).matches())
            throw new IllegalArgumentException("invalid asset bundle: " + bundle);
        List<String> bundles = includedBundles(modules, bundle);
        List<ModuleEntry> entries = new ArrayList<>();
        for (String addon : modules.installed()) {
            if (!AddonPackage.exists(addon, ASSET_FILE)) continue;
            try {
                Document doc = parse(AddonPackage.text(addon, ASSET_FILE));
                NodeList templates = doc.getElementsByTagName("template");
                for (int i = 0; i < templates.getLength(); i++) {
                    Element t = (Element) templates.item(i);
                    String id = t.getAttribute("id").isEmpty() ? t.getAttribute("t-name") : t.getAttribute("id");
                    if (!bundles.contains(id)) continue;
                    NodeList children = t.getChildNodes();
                    for (int j = 0; j < children.getLength(); j++) {
                        if (!(children.item(j) instanceof Element el) || !"script".equals(el.getTagName())) continue;
                        String raw = el.getAttribute("data-module");
                        String rawDeps = el.getAttribute("data-deps");
                        if (raw.isBlank()) {
                            if (!rawDeps.isBlank())
                                throw new IllegalArgumentException("data-deps requires data-module in " + addon);
                            continue;
                        }
                        if (!MODULE.matcher(raw).matches())
                            throw new IllegalArgumentException("invalid module name: " + raw);
                        String name = addon + "." + raw;
                        List<String> deps = new ArrayList<>();
                        if (!rawDeps.isBlank()) {
                            for (String part : rawDeps.split(",")) {
                                String dep = part.trim();
                                if (dep.isEmpty()) continue;
                                if (!MODULE.matcher(dep).matches())
                                    throw new IllegalArgumentException("invalid module dependency: " + dep);
                                deps.add(dep);
                            }
                        }
                        String src = el.getAttribute("src");
                        String prefix = "/web/addons/" + addon + "/";
                        if (!src.startsWith(prefix) || src.contains("..") || src.contains("\\"))
                            throw new IllegalArgumentException("invalid asset reference: " + src);
                        entries.add(new ModuleEntry(name, List.copyOf(deps),
                                src.substring(prefix.length())));
                    }
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("cannot parse assets of " + addon, e);
            }
        }
        if (bundles.contains(BACKEND)) {
            for (Asset asset : addonManifestAssets(modules)) {
                // The web shell declares its modules in data/assets.xml; only
                // other addons need a synthesized <addon>.app.<slug> entry.
                if (!"js".equals(asset.kind()) || WebBackend.NAME.equals(asset.addon())) continue;
                String name = moduleName(asset.addon(), asset);
                if (!MODULE.matcher(name).matches())
                    throw new IllegalArgumentException("invalid addon module name: " + name);
                if (entries.stream().noneMatch(e -> e.name().equals(name)))
                    entries.add(new ModuleEntry(name, List.of(), asset.resource()));
            }
        }
        if (present != null) {
            java.util.Set<String> allowed = present.stream()
                    .map(a -> a.addon() + "/" + a.resource())
                    .collect(java.util.stream.Collectors.toSet());
            entries.removeIf(e -> !allowed.contains(
                    e.name().substring(0, e.name().indexOf('.')) + "/" + e.resource()));
            java.util.Set<String> kept = entries.stream().map(ModuleEntry::name)
                    .collect(java.util.stream.Collectors.toSet());
            entries.replaceAll(e -> new ModuleEntry(e.name(),
                    e.deps().stream().filter(kept::contains).toList(), e.resource()));
        }
        if (entries.size() > MAX_MODULES)
            throw new IllegalArgumentException("module manifest limit exceeded");
        Map<String, ModuleEntry> byName = new LinkedHashMap<>();
        for (ModuleEntry entry : entries) {
            if (byName.putIfAbsent(entry.name(), entry) != null)
                throw new IllegalArgumentException("duplicate module: " + entry.name());
        }
        List<ModuleEntry> resolved = new ArrayList<>();
        for (ModuleEntry entry : entries) {
            List<String> deps = new ArrayList<>();
            for (String rawDep : entry.deps()) {
                String dep = resolveDep(entry.name(), rawDep, byName.keySet());
                deps.add(dep);
            }
            resolved.add(new ModuleEntry(entry.name(), List.copyOf(deps), entry.resource()));
        }
        for (ModuleEntry entry : resolved) {
            for (String dep : entry.deps()) {
                if (!byName.containsKey(dep))
                    throw new IllegalArgumentException("unknown dependency " + dep + " in " + entry.name());
            }
        }
        Map<String, ModuleEntry> finalEntries = new LinkedHashMap<>();
        for (ModuleEntry entry : resolved) finalEntries.put(entry.name(), entry);
        Map<String, Integer> state = new LinkedHashMap<>();
        List<String> order = new ArrayList<>();
        for (String name : finalEntries.keySet()) visit(name, finalEntries, state, order, new ArrayList<>(), 0);
        if (!order.equals(new ArrayList<>(finalEntries.keySet()))) {
            for (int i = 0; i < order.size(); i++) {
                if (!order.get(i).equals(resolved.get(i).name()))
                    throw new IllegalArgumentException("asset order violates module dependency: " + order.get(i));
            }
            throw new IllegalArgumentException("asset order violates module dependency");
        }
        return new ModuleManifest(bundle, List.copyOf(resolved), List.copyOf(order));
    }

    /** Bundle ids reachable through {@code include} directives, in declaration order. */
    public static List<String> includedBundles(ModuleManager modules, String bundle) {
        List<String> out = new ArrayList<>();
        collectBundles(modules, bundle, out, 0);
        return out;
    }

    private static void collectBundles(ModuleManager modules, String bundle,
                                      List<String> out, int depth) {
        if (depth > MAX_DEPTH || out.contains(bundle)) return;
        out.add(bundle);
        for (String addon : modules.installed()) {
            for (AddonPackage.Asset declared : manifestBundleAssets(addon, bundle))
                if ("include".equals(declared.directive())
                        && NAME.matcher(declared.path().trim()).matches())
                    collectBundles(modules, declared.path().trim(), out, depth + 1);
            if (!AddonPackage.exists(addon, ASSET_FILE)) continue;
            try {
                Document doc = parse(AddonPackage.text(addon, ASSET_FILE));
                NodeList templates = doc.getElementsByTagName("template");
                for (int i = 0; i < templates.getLength(); i++) {
                    Element t = (Element) templates.item(i);
                    String id = t.getAttribute("id").isEmpty() ? t.getAttribute("t-name") : t.getAttribute("id");
                    if (!bundle.equals(id)) continue;
                    NodeList children = t.getChildNodes();
                    for (int j = 0; j < children.getLength(); j++) {
                        if (!(children.item(j) instanceof Element el)) continue;
                        if (!"include".equals(attribute(el, "directive", "append"))) continue;
                        String ref = "asset".equals(el.getTagName())
                                ? el.getAttribute("path") : "";
                        if (!ref.isBlank() && NAME.matcher(ref.trim()).matches())
                            collectBundles(modules, ref.trim(), out, depth + 1);
                    }
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("cannot parse assets of " + addon, e);
            }
        }
    }

    /** Resolves bare and addon-relative dependency names against declared module names. */
    private static String resolveDep(String name, String dep, java.util.Set<String> declared) {
        if (declared.contains(dep)) return dep;
        String prefix = name.contains(".") ? name.substring(0, name.lastIndexOf('.') + 1) : "";
        String candidate = prefix + dep;
        if (declared.contains(candidate)) return candidate;
        String addon = name.contains(".") ? name.substring(0, name.indexOf('.')) : "";
        candidate = addon + "." + dep;
        if (declared.contains(candidate)) return candidate;
        return dep;
    }

    private static void visit(String name, Map<String, ModuleEntry> byName,
                              Map<String, Integer> state, List<String> order,
                              List<String> path, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("module dependency depth exceeded: " + name);
        int s = state.getOrDefault(name, 0);
        if (s == 2) return;
        if (s == 1) throw new IllegalArgumentException("circular dependency involving " + name
                + ": " + String.join(" -> ", path.subList(path.indexOf(name), path.size())) + " -> " + name);
        state.put(name, 1);
        path.add(name);
        for (String dep : byName.get(name).deps()) visit(dep, byName, state, order, path, depth + 1);
        path.remove(path.size() - 1);
        state.put(name, 2);
        order.add(name);
    }

    /** Serves a bundle asset by validated version and index, or returns null when absent. */
    public static String content(ModuleManager modules, String bundle, String version,
                                 int index, String ext) {
        return content(modules, bundle, version, index, ext, List.of());
    }

    /** Like {@link #content(ModuleManager, String, String, int, String)}, with ir.asset records. */
    public static String content(ModuleManager modules, String bundle, String version,
                                 int index, String ext, List<Directive> records) {
        return content(resolve(modules, bundle, records), version, index, ext);
    }

    /** Serves an asset of an already resolved bundle, avoiding a second full resolve. */
    public static String content(Bundle bundle, String version, int index, String ext) {
        if (version == null || !VERSION.matcher(version).matches()
                || ext == null || !List.of("css", "scss", "js", "xml").contains(ext))
            return null;
        if (!bundle.version().equals(version) || index < 0 || index >= bundle.assets().size())
            return null;
        Asset asset = bundle.assets().get(index);
        boolean scssAsCss = "css".equals(ext) && "scss".equals(asset.kind());
        if ((!asset.kind().equals(ext) && !scssAsCss)
                || !AddonPackage.exists(asset.addon(), asset.resource()))
            return null;
        String source = source(asset);
        return scssAsCss ? AssetBundleCompiler.scss(source) : source;
    }

    /** Cached source text of a physical bundle asset; addon resources are immutable at runtime. */
    public static String source(Asset asset) {
        return SOURCES.computeIfAbsent(asset.url(),
                url -> AddonPackage.text(asset.addon(), asset.resource()));
    }

    private static Asset validateAsset(String addon, String kind, String ref) {
        String prefix = "/web/addons/" + addon + "/static/";
        if (!ref.startsWith(prefix))
            throw new IllegalArgumentException("asset must stay inside its addon: " + ref);
        if (ref.contains("..") || ref.contains("\\") || ref.contains("?") || ref.contains("#"))
            throw new IllegalArgumentException("invalid asset path: " + ref);
        String resource = ref.substring(("/web/addons/" + addon + "/").length());
        String[] parts = resource.split("/", 2);
        if (parts.length != 2 || !"static".equals(parts[0])
                || !ADDON.matcher(addon).matches() || !RESOURCE.matcher(parts[1]).matches()
                || !parts[1].endsWith("." + kind))
            throw new IllegalArgumentException("invalid asset path: " + ref);
        return new Asset(kind, addon, resource);
    }

    private static String version(List<Asset> assets) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Asset asset : assets) {
                digest.update(asset.url().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(source(asset).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                    .append(Character.forDigit(b & 0xF, 16));
            return hex.substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("cannot hash asset bundle", e);
        }
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        DocumentBuilder b = f.newDocumentBuilder();
        b.setErrorHandler(new DefaultHandler() {
            @Override public void error(SAXParseException e) throws SAXParseException { throw e; }
            @Override public void fatalError(SAXParseException e) throws SAXParseException { throw e; }
        });
        return b.parse(new InputSource(new StringReader(xml)));
    }
}
