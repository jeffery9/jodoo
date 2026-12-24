package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Odoo ir.ui.view semantics: default view selection, arch validation and
 * xpath-based view inheritance (inside / after / before / replace / attributes).
 * Uses only JDK XML APIs; external entities are disabled.
 */
public final class ViewService {
    private ViewService() {}

    /** Lowest-priority active primary view for (model, type), or 0 when none exists. */
    public static int defaultView(Env env, String model, String viewType) {
        int best = 0;
        int priority = Integer.MAX_VALUE;
        String name = null;
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_UI_VIEW, List.of(), List.of())) {
            if (!Values.bool(row.get("active"))) continue;
            if (!"primary".equals(str(row.get("mode")))) continue;
            if (!eq(model, row.get("model")) || !eq(viewType, row.get("type"))) continue;
            int p = num(row.get("priority"));
            String n = str(row.get("name"));
            if (best == 0 || p < priority || (p == priority && compare(name, n) < 0)) {
                best = num(row.get("id"));
                priority = p;
                name = n;
            }
        }
        return best;
    }

    /** Resolved arch of viewId with all active inheriting extension specs applied. */
    public static String combinedArch(Env env, int viewId) {
        Map<String, Object> row = requireView(env, viewId);
        List<Integer> chain = chainToRoot(env, viewId);
        int rootId = chain.get(chain.size() - 1);
        Map<String, Object> root = requireView(env, rootId);
        Document doc = parseArch(str(root.get("arch")));

        // All active extension views transitively inheriting from root, ordered by
        // inheritance depth (root-level specs first), then priority, name and id.
        Map<Integer, Integer> depth = new LinkedHashMap<>();
        List<Map<String, Object>> specs = new ArrayList<>();
        for (Map<String, Object> cand : env.searchRead(IrDefs.IR_UI_VIEW, List.of(), List.of())) {
            int cid = num(cand.get("id"));
            if (cid == rootId || !Values.bool(cand.get("active"))) continue;
            if (!"extension".equals(str(cand.get("mode")))) continue;
            if (cand.get("inherit_id") == null) continue;
            int d = 1;
            int cur = num(cand.get("inherit_id"));
            Set<Integer> seen = new HashSet<>();
            while (cur != rootId && seen.add(cur)) {
                Integer up = inheritIdOf(env, cur);
                if (up == null) break;
                cur = up;
                d++;
            }
            if (cur == rootId) {
                depth.put(cid, d);
                specs.add(cand);
            }
        }
        specs.sort(Comparator
                .comparingInt((Map<String, Object> c) -> depth.get(num(c.get("id"))))
                .thenComparingInt(c -> num(c.get("priority")))
                .thenComparing(c -> str(c.get("name")))
                .thenComparingInt(c -> num(c.get("id"))));
        for (Map<String, Object> spec : specs) applySpecs(doc, str(spec.get("arch")));
        // Odoo primary inheritance mode: resolve the closest primary view, then own specs.
        if (viewId != rootId && "primary".equals(str(row.get("mode"))))
            applySpecs(doc, str(row.get("arch")));
        return serialize(doc);
    }

    /** Odoo get_view: resolves the view id, combines inheritance and returns a descriptor. */
    public static Map<String, Object> getView(Env env, String model, String viewType, Integer viewId) {
        int id = viewId == null || viewId == 0 ? defaultView(env, model, viewType) : viewId;
        if (id == 0)
            throw new IllegalArgumentException("no default view for " + model + "." + viewType);
        Map<String, Object> row = requireView(env, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", row.get("name"));
        out.put("type", row.get("type"));
        out.put("model", row.get("model"));
        out.put("priority", row.get("priority"));
        out.put("mode", row.get("mode"));
        String arch = combinedArch(env, id);
        out.put("arch", arch);
        out.put("ir", ViewIrCompiler.compile(arch));
        if (env.reg.model(XmlIds.MODEL) != null)
            out.put("xmlid", XmlIds.externalId(env, IrDefs.IR_UI_VIEW, id));
        return out;
    }

    /** Validates arch XML well-formedness, root tag, duplicate ids and xpath expressions. */
    public static void validateArch(String arch, String viewType, boolean extension) {
        if (arch == null || arch.isBlank()) return;
        Document doc = parseArch(arch);
        Element root = doc.getDocumentElement();
        if (extension) {
            if (!hasSpec(root))
                throw new IllegalArgumentException("extension arch requires xpath or position specs");
            for (Element spec : specsOf(root)) checkXPath(exprOf(spec));
            return;
        }
        Set<String> allowed = allowedRoots(viewType);
        if (!allowed.contains(root.getTagName()))
            throw new IllegalArgumentException("invalid root tag " + root.getTagName()
                    + " for view type " + viewType);
        Set<String> ids = new HashSet<>();
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            if (el.hasAttribute("id") && !ids.add(el.getAttribute("id")))
                throw new IllegalArgumentException("duplicate id in arch: " + el.getAttribute("id"));
            if ("xpath".equals(el.getTagName()))
                throw new IllegalArgumentException("xpath is only allowed in extension views");
        }
    }

    /** Rejects inheritance cycles and delegates arch validation. */
    public static void checkInheritance(Env env, Map<String, Object> vals, Integer selfId) {
        Integer inheritId = vals.containsKey("inherit_id")
                ? (vals.get("inherit_id") == null ? null : num(vals.get("inherit_id")))
                : (selfId == null ? null : inheritIdOf(env, selfId));
        if (inheritId != null) {
            Set<Integer> seen = new HashSet<>();
            if (selfId != null) seen.add(selfId);
            int cur = inheritId;
            while (true) {
                if (!seen.add(cur))
                    throw new IllegalArgumentException("cyclic view inheritance at #" + cur);
                Integer parent = inheritIdOf(env, cur);
                if (parent == null) break;
                cur = parent;
            }
        }
        String mode = vals.containsKey("mode")
                ? str(vals.get("mode"))
                : (selfId == null ? "extension" : str(env.read(IrDefs.IR_UI_VIEW, selfId, "mode")));
        if (mode == null) mode = "extension";
        if (!"primary".equals(mode) && !"extension".equals(mode))
            throw new IllegalArgumentException("invalid view mode: " + mode);
        String type = vals.containsKey("type")
                ? str(vals.get("type"))
                : (selfId == null ? null : str(env.read(IrDefs.IR_UI_VIEW, selfId, "type")));
        Object arch = vals.containsKey("arch")
                ? vals.get("arch")
                : (selfId == null ? null : env.read(IrDefs.IR_UI_VIEW, selfId, "arch"));
        validateArch(arch == null ? null : String.valueOf(arch), type,
                inheritId != null || "extension".equals(mode));
    }

    private static List<Integer> chainToRoot(Env env, int viewId) {
        List<Integer> chain = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        int cur = viewId;
        while (true) {
            if (!seen.add(cur))
                throw new IllegalArgumentException("cyclic view inheritance at #" + cur);
            chain.add(cur);
            Integer parent = inheritIdOf(env, cur);
            if (parent == null) break;
            cur = parent;
        }
        return chain;
    }

    private static Integer inheritIdOf(Env env, int id) {
        Map<String, Object> row = env.store.get(IrDefs.IR_UI_VIEW, id);
        if (row == null) throw new IllegalArgumentException("missing ir.ui.view row #" + id);
        return row.get("inherit_id") == null ? null : num(row.get("inherit_id"));
    }

    private static Map<String, Object> requireView(Env env, int id) {
        Map<String, Object> row = env.store.get(IrDefs.IR_UI_VIEW, id);
        if (row == null) throw new IllegalArgumentException("missing ir.ui.view row #" + id);
        return row;
    }

    private static Set<String> allowedRoots(String viewType) {
        return switch (viewType == null ? "" : viewType) {
            case "list", "tree" -> Set.of("list", "tree");
            case "form" -> Set.of("form");
            case "search" -> Set.of("search");
            case "kanban" -> Set.of("kanban");
            case "graph" -> Set.of("graph");
            case "pivot" -> Set.of("pivot");
            case "calendar" -> Set.of("calendar");
            case "qweb" -> Set.of("t", "template", "div", "span", "data");
            default -> throw new IllegalArgumentException("invalid view type: " + viewType);
        };
    }

    /** Applies all top-level xpath / position specs from an extension arch. */
    private static void applySpecs(Document doc, String specArch) {
        if (specArch == null || specArch.isBlank()) return;
        Element root = parseArch(specArch).getDocumentElement();
        List<Element> list = specsOf(root);
        if (list.isEmpty()) throw new IllegalArgumentException("invalid view inheritance spec");
        for (Element spec : list) applySpec(doc, spec);
    }

    private static void applySpec(Document doc, Element spec) {
        String expr = exprOf(spec);
        checkXPath(expr);
        String position = spec.getAttribute("position");
        if (position.isEmpty()) position = "inside";
        List<Node> targets = evaluate(doc, expr);
        if (targets.isEmpty())
            throw new IllegalArgumentException("view inheritance locator not found: " + expr);
        for (Node target : targets) {
            switch (position) {
                case "attributes" -> applyAttributes(target, spec);
                case "replace" -> {
                    List<Node> children = importedChildren(doc, spec);
                    Node parent = target.getParentNode();
                    if (children.isEmpty()) parent.removeChild(target);
                    else {
                        for (Node child : children) parent.insertBefore(child, target);
                        parent.removeChild(target);
                    }
                }
                case "inside" -> {
                    if (target.getNodeType() != Node.ELEMENT_NODE)
                        throw new IllegalArgumentException("inside requires an element target: " + expr);
                    for (Node child : importedChildren(doc, spec)) target.appendChild(child);
                }
                case "before" -> {
                    Node parent = target.getParentNode();
                    for (Node child : importedChildren(doc, spec)) parent.insertBefore(child, target);
                }
                case "after" -> {
                    Node parent = target.getParentNode();
                    Node next = target.getNextSibling();
                    for (Node child : importedChildren(doc, spec)) parent.insertBefore(child, next);
                }
                default -> throw new IllegalArgumentException("invalid xpath position: " + position);
            }
        }
    }

    private static void applyAttributes(Node target, Element spec) {
        if (target.getNodeType() != Node.ELEMENT_NODE)
            throw new IllegalArgumentException("attributes requires an element target");
        Element el = (Element) target;
        NodeList attrs = spec.getChildNodes();
        for (int i = 0; i < attrs.getLength(); i++) {
            if (!(attrs.item(i) instanceof Element a) || !"attribute".equals(a.getTagName())) continue;
            String name = a.getAttribute("name");
            if (name.isEmpty()) throw new IllegalArgumentException("attribute requires name");
            if (a.hasAttribute("value")) el.setAttribute(name, a.getAttribute("value"));
            else if (!a.getTextContent().isBlank()) el.setAttribute(name, a.getTextContent().trim());
            else el.removeAttribute(name);
        }
    }

    private static List<Node> importedChildren(Document doc, Element spec) {
        List<Node> out = new ArrayList<>();
        NodeList children = spec.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE || child.getNodeType() == Node.TEXT_NODE
                    && !child.getTextContent().isBlank())
                out.add(doc.importNode(child, true));
        }
        return out;
    }

    private static boolean hasSpec(Element root) {
        return "xpath".equals(root.getTagName()) || root.hasAttribute("position") || !specsOf(root).isEmpty();
    }

    private static List<Element> specsOf(Element root) {
        List<Element> out = new ArrayList<>();
        if ("xpath".equals(root.getTagName()) || root.hasAttribute("position")) {
            out.add(root);
            return out;
        }
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++)
            if (children.item(i) instanceof Element el
                    && ("xpath".equals(el.getTagName()) || el.hasAttribute("position")))
                out.add(el);
        return out;
    }

    private static String exprOf(Element spec) {
        String expr = spec.getAttribute("expr");
        if (!expr.isEmpty()) return expr;
        String name = spec.getAttribute("name");
        if (!name.isEmpty()) return ".//*[@name='" + name.replace("'", "") + "']";
        throw new IllegalArgumentException("xpath requires expr or name");
    }

    private static void checkXPath(String expr) {
        try { XPathFactory.newInstance().newXPath().compile(expr); }
        catch (XPathExpressionException e) {
            throw new IllegalArgumentException("invalid xpath: " + expr, e);
        }
    }

    private static List<Node> evaluate(Document doc, String expr) {
        try {
            XPath xpath = XPathFactory.newInstance().newXPath();
            NodeList nodes = (NodeList) xpath.evaluate(expr, doc, XPathConstants.NODESET);
            List<Node> out = new ArrayList<>();
            for (int i = 0; i < nodes.getLength(); i++) out.add(nodes.item(i));
            return out;
        } catch (XPathExpressionException e) {
            throw new IllegalArgumentException("invalid xpath: " + expr, e);
        }
    }

    static Document parseArch(String arch) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(new DefaultHandler() {
                @Override public void error(SAXParseException e) throws SAXException { throw e; }
                @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
            });
            return b.parse(new InputSource(new StringReader(arch)));
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid arch: " + e.getMessage(), e);
        }
    }

    private static String serialize(Document doc) {
        try {
            Transformer t = TransformerFactory.newInstance().newTransformer();
            t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            StringWriter w = new StringWriter();
            t.transform(new DOMSource(doc), new StreamResult(w));
            return w.toString();
        } catch (Exception e) {
            throw new IllegalStateException("cannot serialize view arch", e);
        }
    }

    private static boolean eq(Object a, Object b) { return java.util.Objects.equals(a, b); }
    private static int compare(String a, String b) {
        return String.valueOf(a == null ? "" : a).compareTo(String.valueOf(b == null ? "" : b));
    }
    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
}
