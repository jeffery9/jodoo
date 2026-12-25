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

    private AssetPipeline() {}

    public record Asset(String kind, String addon, String resource) {
        public String url() { return "/web/addons/" + addon + "/" + resource; }
    }

    public record Bundle(String name, String version, List<Asset> assets) {
        public List<String> css() {
            return assets.stream().filter(a -> "css".equals(a.kind())).map(Asset::url).toList();
        }
        public List<String> js() {
            return assets.stream().filter(a -> "js".equals(a.kind())).map(Asset::url).toList();
        }
        public Map<String, Object> descriptor() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("version", version);
            out.put("css", css());
            out.put("js", js());
            return out;
        }
        public String tags() {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < assets.size(); i++) {
                Asset a = assets.get(i);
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
        return new Bundle(bundle, version(assets), List.copyOf(assets));
    }

    /** Serves a bundle asset by validated version and index, or returns null when absent. */
    public static String content(ModuleManager modules, String bundle, String version,
                                 int index, String ext) {
        if (version == null || !VERSION.matcher(version).matches()
                || ext == null || (!"css".equals(ext) && !"js".equals(ext))) return null;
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
