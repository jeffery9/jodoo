package jodoo.core.ir;

import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ahead-of-time compiler from combined Odoo view XML arch to a flat semantic
 * JSON IR consumed by the browser runtime.
 *
 * <p>Compilation happens once on the server per distinct arch string and is
 * cached in a bounded immutable map. The browser runtime hydrates the semantic
 * tree with modifiers and directive metadata instead of parsing XML with
 * {@code DOMParser}. No external entities, scripts or dynamic code generation
 * are involved.</p>
 */
public final class ViewIrCompiler {
    private static final int MAX_CACHE = 1024;
    private static final ConcurrentHashMap<String, Map<String, Object>> CACHE =
            new ConcurrentHashMap<>();

    private ViewIrCompiler() {}

    /** Compiles arch to a semantic IR node, or null when the arch is empty. */
    public static Map<String, Object> compile(String arch) {
        if (arch == null || arch.isBlank()) return null;
        Map<String, Object> cached = CACHE.get(arch);
        if (cached != null) return cached;
        Map<String, Object> ir = compileTree(ViewService.parseArch(arch).getDocumentElement());
        if (CACHE.size() >= MAX_CACHE) CACHE.clear();
        Map<String, Object> previous = CACHE.putIfAbsent(arch, ir);
        return previous != null ? previous : ir;
    }

    /** Number of distinct compiled arch descriptors currently cached. */
    public static int cacheSize() { return CACHE.size(); }

    /** Clears the compiled arch cache; useful when validating memory bounds. */
    public static void clearCache() { CACHE.clear(); }

    private static Map<String, Object> compileTree(Element element) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("tag", element.getTagName().toLowerCase());
        Map<String, Object> attrs = new LinkedHashMap<>();
        NamedNodeMap map = element.getAttributes();
        for (int i = 0; i < map.getLength(); i++) {
            Node a = map.item(i);
            if (a != null && a.getNodeName() != null)
                attrs.put(a.getNodeName(), a.getNodeValue() == null ? "" : a.getNodeValue());
        }
        node.put("attrs", attrs);

        List<Object> children = new ArrayList<>();
        NodeList nodes = element.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node child = nodes.item(i);
            if (child == null) continue;
            if (child.getNodeType() == Node.TEXT_NODE) {
                String text = child.getTextContent();
                if (text != null && !text.isBlank()) {
                    Map<String, Object> textNode = new LinkedHashMap<>();
                    textNode.put("type", "text");
                    textNode.put("text", text);
                    children.add(textNode);
                }
            } else if (child.getNodeType() == Node.ELEMENT_NODE) {
                children.add(compileTree((Element) child));
            }
        }
        if (!children.isEmpty()) node.put("children", children);
        return node;
    }
}
