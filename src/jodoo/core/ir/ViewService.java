package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.meta.Model;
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
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Odoo ir.ui.view semantics: default view selection, arch validation and
 * xpath-based view inheritance (inside / after / before / replace / attributes).
 * Uses only JDK XML APIs; external entities are disabled.
 */
public final class ViewService {
    private ViewService() {}

    /** Odoo 20 ir.ui.view._get_view_info() default set; installed modules may extend it. */
    public static final List<String> DEFAULT_VIEW_INFO_TYPES = List.of(
            "list", "form", "graph", "pivot", "kanban", "calendar", "search", "gantt");

    private static final CopyOnWriteArrayList<Function<Env, Collection<String>>> VIEW_INFO_PROVIDERS =
            new CopyOnWriteArrayList<>();

    /** Register an installed-module _get_view_info() provider. */
    public static boolean registerViewInfoProvider(Function<Env, Collection<String>> provider) {
        if (provider == null) return false;
        VIEW_INFO_PROVIDERS.addIfAbsent(provider);
        return true;
    }

    public static void unregisterViewInfoProvider(Function<Env, Collection<String>> provider) {
        if (provider != null) VIEW_INFO_PROVIDERS.remove(provider);
    }

    /** JWC-VIEW-001: open set returned by ir.ui.view._get_view_info(). */
    public static List<String> getViewInfoTypes(Env env) {
        Set<String> types = new LinkedHashSet<>(DEFAULT_VIEW_INFO_TYPES);
        for (Function<Env, Collection<String>> provider : VIEW_INFO_PROVIDERS) {
            Collection<String> contributed = provider.apply(env);
            if (contributed == null) continue;
            for (String type : contributed)
                if (type != null && !type.isBlank()) types.add(type);
        }
        return List.copyOf(types);
    }

    /** JWC-VIEW-001: session.view_info domain built from the type selection and _get_view_info(). */
    public static Map<String, Object> viewInfo(Env env) {
        Set<String> allowed = new LinkedHashSet<>(getViewInfoTypes(env));
        Set<String> declared = new LinkedHashSet<>();
        Model viewModel = env.reg.model(IrDefs.IR_UI_VIEW);
        if (viewModel != null && viewModel.fields.get("type") != null)
            declared.addAll(viewModel.fields.get("type").selection);
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_UI_VIEW, List.of(), List.of("type"))) {
            Object value = row.get("type");
            if (value != null) declared.add(str(value));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (String type : declared) {
            if ("qweb".equals(type) || !allowed.contains(type)) continue;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("display_name", displayName(type));
            entry.put("icon", "oi-view-" + ("tree".equals(type) ? "list" : type));
            entry.put("multi_record", !"form".equals(type));
            out.put(type, entry);
        }
        return out;
    }

    private static String displayName(String type) {
        return switch (type) {
            case "tree" -> "List";
            case "list" -> "List";
            case "form" -> "Form";
            case "graph" -> "Graph";
            case "pivot" -> "Pivot";
            case "kanban" -> "Kanban";
            case "calendar" -> "Calendar";
            case "search" -> "Search";
            case "card" -> "Card";
            default -> type.substring(0, 1).toUpperCase(java.util.Locale.ROOT)
                    + type.substring(1);
        };
    }

    /** Lowest-priority active primary view for (model, type), or 0 when none exists. */
    public static int defaultView(Env env, String model, String viewType) {
        int best = 0;
        int priority = Integer.MAX_VALUE;
        String name = null;
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_UI_VIEW,
                List.of(List.of("model", "=", model), List.of("type", "=", viewType)),
                List.of("id", "priority", "name", "active", "mode"))) {
            if (!Values.bool(row.get("active"))) continue;
            if (!"primary".equals(str(row.get("mode")))) continue;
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
        return combine(env, viewId, null);
    }

    private static String combine(Env env, int viewId, Map<String, Object> pending) {
        Map<String, Object> row = requireView(env, viewId);
        List<Integer> chain = chainToRoot(env, viewId);
        int rootId = chain.get(chain.size() - 1);
        Map<String, Object> root = requireView(env, rootId);
        Document doc = parseArch(archOf(root));

        // JWC-ARCH-001 / §16.2.1: ancestor-to-descendant FIFO expansion of active
        // inheriting views. Each ancestor's direct children are ordered by
        // (priority, name, id); their specs are applied before those of descendants.
        Map<Integer, List<Map<String, Object>>> children = new LinkedHashMap<>();
        for (Map<String, Object> cand : env.searchRead(IrDefs.IR_UI_VIEW, List.of(),
                List.of("id", "inherit_id", "priority", "name", "active", "mode",
                        "arch_db", "arch", "arch_fs"))) {
            int cid = num(cand.get("id"));
            if (cid == rootId || !Values.bool(cand.get("active"))) continue;
            if (!"extension".equals(str(cand.get("mode")))) continue;
            Object parent = cand.get("inherit_id");
            if (parent == null) continue;
            children.computeIfAbsent(num(parent), k -> new ArrayList<>()).add(cand);
        }
        if (pending != null && pending.get("inherit_id") != null)
            children.computeIfAbsent(num(pending.get("inherit_id")), k -> new ArrayList<>()).add(pending);
        Comparator<Map<String, Object>> specOrder = Comparator
                .comparingInt((Map<String, Object> c) -> num(c.get("priority")))
                .thenComparing(c -> str(c.get("name")))
                .thenComparingInt(c -> num(c.get("id")));
        for (List<Map<String, Object>> list : children.values()) list.sort(specOrder);
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
        Set<Integer> visited = new HashSet<>();
        queue.add(rootId);
        while (!queue.isEmpty()) {
            int current = queue.poll();
            if (!visited.add(current)) continue;
            for (Map<String, Object> spec : children.getOrDefault(current, List.of())) {
                applySpecs(doc, archOf(spec));
                queue.add(num(spec.get("id")));
            }
        }
        // Odoo primary inheritance mode: resolve the closest primary view, then own specs.
        if (viewId != rootId && "primary".equals(str(row.get("mode"))))
            applySpecs(doc, archOf(row));
        return serialize(doc);
    }

    /** Odoo get_view: resolves the view id, combines inheritance and returns a descriptor. */
    public static Map<String, Object> getView(Env env, String model, String viewType, Integer viewId) {
        return getView(env, model, viewType, viewId,
                jodoo.core.orm.I18nService.activeLang(env), true);
    }

    /**
     * Odoo get_view with explicit language and postprocess options. Translation uses
     * the existing catalog (no {@code ir.translation} table); postprocess strips
     * elements whose {@code groups} attribute denies the caller access.
     */
    public static Map<String, Object> getView(Env env, String model, String viewType,
                                              Integer viewId, String lang, boolean postprocess) {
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
        out.put("arch_fs", row.get("arch_fs"));
        out.put("postprocess", row.get("postprocess"));
        String rawRoot = archOf(rootOf(env, id));
        out.put("arch_prev", rawRoot);
        String arch = combinedArch(env, id);
        arch = translateArch(env, arch, lang);
        arch = postprocessArch(env, arch, postprocess && Values.bool(row.get("postprocess")));
        out.put("arch", arch);
        out.put("ir", ViewIrCompiler.compile(arch));
        if (env.reg.model(XmlIds.MODEL) != null)
            out.put("xmlid", XmlIds.externalId(env, IrDefs.IR_UI_VIEW, id));
        return out;
    }

    private static Map<String, Object> rootOf(Env env, int viewId) {
        List<Integer> chain = chainToRoot(env, viewId);
        return requireView(env, chain.get(chain.size() - 1));
    }

    /** Effective arch: canonical {@code arch_db}, legacy {@code arch}, or classpath {@code arch_fs}. */
    public static String archOf(Map<String, Object> row) {
        String db = str(row.get("arch_db"));
        if (db != null && !db.isBlank()) return db;
        String legacy = str(row.get("arch"));
        if (legacy != null && !legacy.isBlank()) return legacy;
        String fs = str(row.get("arch_fs"));
        return fs == null || fs.isBlank() ? null : loadArchFs(fs);
    }

    private static final java.util.regex.Pattern ARCH_FS = java.util.regex.Pattern.compile(
            "^[a-z][a-z0-9_]*\\/([A-Za-z0-9_.-]+\\/)*[A-Za-z0-9_.-]+\\.xml$");

    /** Validates {@code <addon>/<relative.xml>} and reads the arch from the classpath. */
    public static String validateArchFs(String path) {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("invalid arch_fs path");
        if (!ARCH_FS.matcher(path).matches() || path.contains("..") || path.contains("\\"))
            throw new IllegalArgumentException("invalid arch_fs path: " + path);
        return path;
    }

    private static String loadArchFs(String path) {
        validateArchFs(path);
        String resource = "/addons/" + path;
        try (java.io.InputStream in = ViewService.class.getResourceAsStream(resource)) {
            if (in == null) throw new IllegalArgumentException("missing arch_fs resource: " + path);
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            Element root = parseArch(content).getDocumentElement();
            if ("record".equals(root.getTagName()) || "data".equals(root.getTagName())
                    || "odoo".equals(root.getTagName())) {
                NodeList fields = root.getElementsByTagName("field");
                for (int i = 0; i < fields.getLength(); i++) {
                    Element f = (Element) fields.item(i);
                    if ("arch_db".equals(f.getAttribute("name")) || "arch".equals(f.getAttribute("name")))
                        return innerXml(f);
                }
            }
            return content;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read arch_fs resource: " + path, e);
        }
    }

    /** Mirrors {@code arch} and {@code arch_db}, validates {@code arch_fs}/{@code postprocess}. */
    public static Map<String, Object> normalizeViewVals(Map<String, Object> vals) {
        Map<String, Object> out = new LinkedHashMap<>(vals);
        Object db = out.get("arch_db");
        Object legacy = out.get("arch");
        if (db != null && !out.containsKey("arch")) out.put("arch", db);
        if (legacy != null && !out.containsKey("arch_db")) out.put("arch_db", legacy);
        if (out.containsKey("arch_fs") && out.get("arch_fs") != null) {
            String fs = validateArchFs(String.valueOf(out.get("arch_fs")));
            out.put("arch_fs", fs);
            if (!hasText(out.get("arch_db")) && !hasText(out.get("arch"))) {
                String loaded = loadArchFs(fs);
                out.put("arch", loaded);
                out.put("arch_db", loaded);
            }
        }
        if (out.containsKey("postprocess")) out.put("postprocess", Values.bool(out.get("postprocess")));
        return out;
    }

    private static boolean hasText(Object o) { return o != null && !String.valueOf(o).isBlank(); }

    /** Translates user-visible arch attributes using the active language catalog. */
    public static String translateArch(Env env, String arch, String lang) {
        if (arch == null || arch.isBlank() || lang == null || lang.isBlank()
                || jodoo.core.orm.I18nService.isEnglish(lang)) return arch;
        Env localized = env.withContext(Map.of("lang", lang));
        Document doc = parseArch(arch);
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            for (String attr : List.of("string", "help", "placeholder", "title", "confirm",
                    "sum", "avg", "tooltip")) {
                if (!el.hasAttribute(attr)) continue;
                String src = el.getAttribute(attr);
                if (!src.isBlank()) el.setAttribute(attr,
                        jodoo.core.orm.I18nService.gettext(localized, src));
            }
        }
        return serialize(doc);
    }

    /** Odoo view postprocess: removes elements denied to the caller by {@code groups}. */
    public static String postprocessArch(Env env, String arch, boolean enabled) {
        if (!enabled || arch == null || arch.isBlank() || env.uid == Env.SUPERUSER_ID) return arch;
        if (env.reg.model(jodoo.core.res.ResDefs.RES_GROUPS) == null) return arch;
        Document doc = parseArch(arch);
        NodeList all = doc.getElementsByTagName("*");
        List<Element> denied = new ArrayList<>();
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            String groups = el.getAttribute("groups");
            if (groups.isBlank()) continue;
            boolean allowed = false;
            for (String xmlid : groups.split(",")) {
                String key = xmlid.trim();
                if (!key.isEmpty() && jodoo.core.res.GroupService.hasGroup(env, env.uid, key)) {
                    allowed = true;
                    break;
                }
            }
            if (!allowed) denied.add(el);
        }
        for (Element el : denied) el.getParentNode().removeChild(el);
        return denied.isEmpty() ? arch : serialize(doc);
    }

    /** Validates arch XML well-formedness, root tag, duplicate ids and xpath expressions. */
    public static void validateArch(String arch, String viewType, boolean extension) {
        if (arch == null || arch.isBlank()) return;
        Document doc = parseArch(arch);
        Element root = doc.getDocumentElement();
        if (extension) {
            if (!hasSpec(root))
                throw new IllegalArgumentException("extension arch requires xpath or position specs");
            for (Element spec : specsOf(root)) {
                checkXPath(exprOf(spec));
                String position = spec.getAttribute("position");
                if (!position.isEmpty() && !POSITIONS.contains(position))
                    throw new IllegalArgumentException("invalid xpath position: " + position);
                String mode = spec.getAttribute("mode");
                if (!mode.isEmpty() && !"outer".equals(mode) && !"inner".equals(mode))
                    throw new IllegalArgumentException("invalid replace mode: " + mode);
                NodeList attrs = spec.getElementsByTagName("attribute");
                for (int i = 0; i < attrs.getLength(); i++) {
                    String sep = ((Element) attrs.item(i)).getAttribute("separator");
                    if (!sep.isEmpty() && !SEPARATORS.contains(sep))
                        throw new IllegalArgumentException("invalid attribute separator: " + sep);
                }
            }
            return;
        }
        Set<String> allowed = allowedRoots(viewType);
        if (!allowed.contains(root.getTagName()))
            throw new IllegalArgumentException("invalid root tag " + root.getTagName()
                    + " for view type " + viewType);
        if ("map".equals(viewType)) jodoo.core.geo.MapView.validateArch(doc);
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
        Map<String, Object> effective = new LinkedHashMap<>(vals);
        effective.put("arch", vals.containsKey("arch")
                ? vals.get("arch") : (selfId == null ? null : env.read(IrDefs.IR_UI_VIEW, selfId, "arch_db")));
        Object arch = archOf(effective);
        validateArch(arch == null ? null : String.valueOf(arch), type,
                inheritId != null || "extension".equals(mode));
        // §16.2.3: validate inheritance resolvability at write time as well as load time.
        if (inheritId != null && selfId == null && arch != null && !String.valueOf(arch).isBlank()
                && Values.bool(vals.containsKey("active") ? vals.get("active") : true)) {
            effective.putIfAbsent("priority", 0);
            effective.putIfAbsent("name", "");
            effective.putIfAbsent("active", true);
            effective.putIfAbsent("id", Integer.MAX_VALUE);
            List<Integer> chain = chainToRoot(env, inheritId);
            combine(env, chain.get(chain.size() - 1), effective);
        }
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
            case "map" -> Set.of("map");
            case "qweb" -> Set.of("t", "template", "div", "span", "data");
            default -> throw new IllegalArgumentException("invalid view type: " + viewType);
        };
    }

    private static final Set<String> PYTHON_ATTRIBUTES = Set.of(
            "invisible", "readonly", "required", "column_invisible", "domain",
            "context", "attrs", "states");
    private static final Set<String> POSITIONS = Set.of(
            "inside", "before", "after", "replace", "attributes", "move");
    private static final Set<String> SEPARATORS = Set.of(",", "and", "or");

    private static boolean isPythonAttribute(String name) {
        return PYTHON_ATTRIBUTES.contains(name) || name.startsWith("decoration-");
    }

    /** Applies all spec nodes from an extension arch, expanding <data> wrappers FIFO. */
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
        if (!POSITIONS.contains(position))
            throw new IllegalArgumentException("invalid xpath position: " + position);
        String mode = spec.getAttribute("mode");
        if (!mode.isEmpty() && !"outer".equals(mode) && !"inner".equals(mode))
            throw new IllegalArgumentException("invalid replace mode: " + mode);
        List<Node> targets = evaluate(doc, expr);
        if (targets.isEmpty())
            throw new IllegalArgumentException("view inheritance locator not found: " + expr);
        for (Node target : targets) {
            switch (position) {
                case "attributes" -> applyAttributes(target, spec);
                case "move" -> applyMove(doc, target, spec);
                case "replace" -> {
                    String targetXml = "outer".equals(mode) || mode.isEmpty()
                            ? serializeNode(target) : null;
                    List<Node> children = importedChildren(doc, spec, targetXml);
                    if ("inner".equals(mode)) {
                        if (target.getNodeType() != Node.ELEMENT_NODE)
                            throw new IllegalArgumentException("inner replace requires an element target: " + expr);
                        while (target.hasChildNodes()) target.removeChild(target.getFirstChild());
                        for (Node child : children) target.appendChild(child);
                    } else {
                        Node parent = target.getParentNode();
                        if (parent == null) {
                            // Odoo allows replacing the root element of a view.
                            if (children.size() != 1 || children.get(0).getNodeType() != Node.ELEMENT_NODE)
                                throw new IllegalArgumentException("root replace requires one element");
                            doc.replaceChild(children.get(0), target);
                        } else {
                            for (Node child : children) parent.insertBefore(child, target);
                            parent.removeChild(target);
                        }
                    }
                }
                case "inside" -> {
                    if (target.getNodeType() != Node.ELEMENT_NODE)
                        throw new IllegalArgumentException("inside requires an element target: " + expr);
                    for (Node child : importedChildren(doc, spec, null)) target.appendChild(child);
                }
                case "before" -> {
                    Node parent = target.getParentNode();
                    for (Node child : importedChildren(doc, spec, null)) parent.insertBefore(child, target);
                }
                case "after" -> {
                    Node parent = target.getParentNode();
                    Node next = target.getNextSibling();
                    for (Node child : importedChildren(doc, spec, null)) parent.insertBefore(child, next);
                }
                default -> throw new IllegalArgumentException("invalid xpath position: " + position);
            }
        }
    }

    /** Odoo position="move": relocate the target next to the move spec's sibling anchor. */
    private static void applyMove(Document doc, Node target, Element spec) {
        Node sibling = spec.getPreviousSibling();
        while (sibling != null && !(sibling instanceof Element)) sibling = sibling.getPreviousSibling();
        boolean after = sibling != null;
        if (!after) {
            sibling = spec.getNextSibling();
            while (sibling != null && !(sibling instanceof Element)) sibling = sibling.getNextSibling();
        }
        if (!(sibling instanceof Element anchor))
            throw new IllegalArgumentException("move requires a sibling anchor in its <data> wrapper");
        String anchorExpr = anchor.getAttribute("expr");
        if (anchorExpr.isEmpty()) anchorExpr = exprOf(anchor);
        List<Node> anchors = evaluate(doc, anchorExpr);
        if (anchors.isEmpty())
            throw new IllegalArgumentException("move anchor not found: " + anchorExpr);
        Node anchorNode = anchors.get(0);
        Node destinationParent = after ? anchorNode.getParentNode() : anchorNode.getParentNode();
        if (destinationParent == null || target == destinationParent
                || isAncestor(target, destinationParent))
            throw new IllegalArgumentException("move cannot relocate a node into its own subtree");
        target.getParentNode().removeChild(target);
        if (after) destinationParent.insertBefore(target, anchorNode.getNextSibling());
        else destinationParent.insertBefore(target, anchorNode);
    }

    private static boolean isAncestor(Node candidate, Node node) {
        for (Node cur = node; cur != null; cur = cur.getParentNode())
            if (cur == candidate) return true;
        return false;
    }

    /** Odoo §16.2.2 attribute composition with add/remove, separator and empty-result removal. */
    private static void applyAttributes(Node target, Element spec) {
        if (target.getNodeType() != Node.ELEMENT_NODE)
            throw new IllegalArgumentException("attributes requires an element target");
        Element el = (Element) target;
        NodeList attrs = spec.getChildNodes();
        for (int i = 0; i < attrs.getLength(); i++) {
            if (!(attrs.item(i) instanceof Element a) || !"attribute".equals(a.getTagName())) continue;
            String name = a.getAttribute("name");
            if (name.isEmpty()) throw new IllegalArgumentException("attribute requires name");
            String sep = a.getAttribute("separator");
            if (!sep.isEmpty() && !SEPARATORS.contains(sep))
                throw new IllegalArgumentException("invalid attribute separator: " + sep);
            String effectiveSep = sep.isEmpty() ? (isPythonAttribute(name) ? "and" : ",") : sep;
            String add = a.getAttribute("add").trim();
            String remove = a.getAttribute("remove").trim();
            String value = a.getAttribute("value");
            String text = a.getTextContent() == null ? "" : a.getTextContent().trim();
            if (add.isEmpty() && remove.isEmpty()) {
                if (!value.isEmpty()) el.setAttribute(name, value);
                else if (!text.isEmpty()) el.setAttribute(name, text);
                else el.removeAttribute(name);
                continue;
            }
            String old = el.hasAttribute(name) ? el.getAttribute(name) : "";
            String composed;
            if (isPythonAttribute(name) && !",".equals(effectiveSep)) {
                List<String> parts = new ArrayList<>();
                for (String part : old.split("\\s+(?:and|or)\\s+")) {
                    String token = stripParens(part);
                    if (!token.isEmpty()) parts.add(token);
                }
                if (!remove.isEmpty()) {
                    Set<String> removeTokens = new HashSet<>(List.of(remove.split("\\s+")));
                    parts.removeIf(removeTokens::contains);
                }
                String base = String.join(" " + effectiveSep + " ", parts);
                if (add.isEmpty()) composed = base;
                else composed = base.isEmpty() ? add
                        : "(" + base + ") " + effectiveSep + " (" + add + ")";
            } else {
                List<String> parts = new ArrayList<>();
                for (String part : old.split("[,\\s]+")) {
                    String token = part.trim();
                    if (!token.isEmpty()) parts.add(token);
                }
                if (!remove.isEmpty()) {
                    Set<String> removeTokens = new HashSet<>(List.of(remove.split("\\s+")));
                    parts.removeIf(removeTokens::contains);
                }
                if (!add.isEmpty()) {
                    for (String token : add.split("\\s+")) {
                        if (!token.isEmpty() && !parts.contains(token)) parts.add(token);
                    }
                }
                composed = String.join(",", parts);
            }
            if (composed.isEmpty()) el.removeAttribute(name);
            else el.setAttribute(name, composed);
        }
    }

    private static String stripParens(String value) {
        String out = value.trim();
        while (out.startsWith("(") && out.endsWith(")")) out = out.substring(1, out.length() - 1).trim();
        return out;
    }

    private static List<Node> importedChildren(Document doc, Element spec, String placeholder) {
        List<Node> out = new ArrayList<>();
        NodeList children = spec.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE || child.getNodeType() == Node.TEXT_NODE
                    && !child.getTextContent().isBlank())
                out.add(importWithPlaceholder(doc, child, placeholder));
        }
        return out;
    }

    private static Node importWithPlaceholder(Document doc, Node node, String placeholder) {
        String xml = serializeNode(node);
        if (placeholder == null || !xml.contains("$0")) return doc.importNode(node, true);
        String expanded = xml.replace("$0", placeholder);
        Document parsed = parseArch("<jodoo_spec_root>" + expanded + "</jodoo_spec_root>");
        Node first = parsed.getDocumentElement().getFirstChild();
        return doc.importNode(first == null ? parsed.getDocumentElement() : first, true);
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
        java.util.ArrayDeque<Node> queue = new java.util.ArrayDeque<>();
        for (Node child : childElements(root)) queue.add(child);
        while (!queue.isEmpty()) {
            Node node = queue.poll();
            if (!(node instanceof Element el)) continue;
            if ("data".equals(el.getTagName())) {
                for (Node child : childElements(el)) queue.add(child);
                continue;
            }
            if ("xpath".equals(el.getTagName()) || el.hasAttribute("position")) out.add(el);
        }
        return out;
    }

    private static List<Element> childElements(Element parent) {
        List<Element> out = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++)
            if (children.item(i) instanceof Element el) out.add(el);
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

    public static Document parseArch(String arch) {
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

    private static String innerXml(Element el) {
        StringBuilder out = new StringBuilder();
        NodeList children = el.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE) out.append(serializeNode(child));
            else if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE)
                out.append(child.getTextContent());
        }
        return out.toString();
    }

    private static String serializeNode(Node node) {
        try {
            Transformer t = TransformerFactory.newInstance().newTransformer();
            t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            StringWriter w = new StringWriter();
            t.transform(new DOMSource(node), new StreamResult(w));
            return w.toString();
        } catch (Exception e) {
            throw new IllegalStateException("cannot serialize node", e);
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
