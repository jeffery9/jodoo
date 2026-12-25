package jodoo.core.web;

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
 * bundles in {@code data/assets.xml} as {@code <template id="web.assets_backend">}
 * with {@code <link rel="stylesheet" href="...">} and {@code <script src="...">}
 * children pointing to their own {@code static/} resources. Bundles are resolved
 * in installed-addon order, content-addressed with a SHA-256 version, and served
 * through strict whitelisted URLs; no external URL or path traversal is allowed.
 */
public final class AssetPipeline {
    public static final String ASSET_FILE = "data/assets.xml";
    public static final String BACKEND = "web.assets_backend";
    private static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");
    private static final Pattern VERSION = Pattern.compile("^[a-f0-9]{16}$");
    private static final Pattern ADDON = Pattern.compile("^[a-z][a-z0-9_]*$");
    private static final Pattern RESOURCE = Pattern.compile("^[A-Za-z0-9_./-]+$");
    private static final Pattern MODULE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_./-]*$");
    private static final int MAX_MODULES = 2048;
    private static final int MAX_DEPTH = 64;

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
            return assets.stream().filter(a -> "css".equals(a.kind())).map(Asset::url).toList();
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
            out.put("modules", manifest.descriptor());
            return out;
        }
        public String tags() {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < assets.size(); i++) {
                Asset a = assets.get(i);
                if ("xml".equals(a.kind())) continue;
                String url = "/web/assets/" + name + "/" + version + "/" + i + "." + a.kind();
                if ("css".equals(a.kind())) {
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
        List<Asset> out = new ArrayList<>();
        for (String addon : modules.installed()) {
            for (AddonPackage.Asset declared : AddonPackage.assets(addon)) {
                if (!"css".equals(declared.kind()) && !"js".equals(declared.kind())
                        && !"xml".equals(declared.kind())) continue;
                Asset asset = validateAsset(addon, declared.kind(),
                        "/web/addons/" + addon + "/" + declared.path());
                if (!out.contains(asset)) out.add(asset);
            }
        }
        return out;
    }

    /** Descriptors of manifest-declared assets that are part of the backend bundle. */
    public static List<Map<String, Object>> addonAssetDescriptors(ModuleManager modules) {
        Bundle bundle = resolve(modules, BACKEND);
        List<Asset> declared = addonManifestAssets(modules);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Asset a : bundle.assets()) {
            if (!declared.contains(a)) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("addon", a.addon());
            row.put("kind", a.kind());
            row.put("path", a.url());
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

    /** Resolves all declared assets of {@code bundle} across installed addons. */
    public static Bundle resolve(ModuleManager modules, String bundle) {
        if (bundle == null || !NAME.matcher(bundle).matches())
            throw new IllegalArgumentException("invalid asset bundle: " + bundle);
        List<Asset> assets = new ArrayList<>();
        for (String addon : modules.installed()) {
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
                        String tag = el.getTagName();
                        String ref = "link".equals(tag) ? el.getAttribute("href")
                                : "script".equals(tag) ? el.getAttribute("src") : null;
                        if (ref == null || ref.isBlank()) continue;
                        String kind = "link".equals(tag) ? "css" : "js";
                        if ("link".equals(tag) && !"stylesheet".equals(el.getAttribute("rel")))
                            throw new IllegalArgumentException("only stylesheet links are allowed: " + ref);
                        assets.add(validateAsset(addon, kind, ref));
                    }
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("cannot parse assets of " + addon, e);
            }
        }
        if (BACKEND.equals(bundle))
            for (Asset asset : addonManifestAssets(modules))
                if (!assets.contains(asset)) assets.add(asset);
        return new Bundle(bundle, version(assets), List.copyOf(assets), moduleManifest(modules, bundle));
    }

    /**
     * Validates the declared {@code data-module} / {@code data-deps} attributes of
     * {@code assets.xml} as an addon-scoped module manifest: duplicate names,
     * unknown dependencies, cycles and declaration order that violates dependency
     * order are all rejected with module names.
     */
    public static ModuleManifest moduleManifest(ModuleManager modules, String bundle) {
        if (bundle == null || !NAME.matcher(bundle).matches())
            throw new IllegalArgumentException("invalid asset bundle: " + bundle);
        List<ModuleEntry> entries = new ArrayList<>();
        for (String addon : modules.installed()) {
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
        if (BACKEND.equals(bundle)) {
            for (Asset asset : addonManifestAssets(modules)) {
                if (!"js".equals(asset.kind())) continue;
                String name = moduleName(asset.addon(), asset);
                if (!MODULE.matcher(name).matches())
                    throw new IllegalArgumentException("invalid addon module name: " + name);
                if (entries.stream().noneMatch(e -> e.name().equals(name)))
                    entries.add(new ModuleEntry(name, List.of(), asset.resource()));
            }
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
        if (version == null || !VERSION.matcher(version).matches()
                || ext == null || (!"css".equals(ext) && !"js".equals(ext) && !"xml".equals(ext)))
            return null;
        Bundle resolved = resolve(modules, bundle);
        if (!resolved.version().equals(version) || index < 0 || index >= resolved.assets().size())
            return null;
        Asset asset = resolved.assets().get(index);
        if (!asset.kind().equals(ext) || !AddonPackage.exists(asset.addon(), asset.resource()))
            return null;
        return AddonPackage.text(asset.addon(), asset.resource());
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
                digest.update(AddonPackage.text(asset.addon(), asset.resource())
                        .getBytes(StandardCharsets.UTF_8));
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
