package jodoo.core.expr;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.store.Store;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Odoo-style prefix domain evaluator: & | ! plus implicit AND and [field, op, value]. */
public final class Domain {
    private static final int ANY_EQ = 0, NONE_EQ = 1, GT = 2, GE = 3, LT = 4, LE = 5,
            ANY_IN = 6, NONE_IN = 7, ANY_LIKE = 8, NONE_LIKE = 9,
            ANY_ILIKE = 10, NONE_ILIKE = 11, BOOL_OR_EQ = 12,
            CHILD_OF = 13, PARENT_OF = 14, SPATIAL = 15,
            ANY_EQ_LIKE = 16, NONE_EQ_LIKE = 17,
            ANY_EQ_ILIKE = 18, NONE_EQ_ILIKE = 19,
            ANY_SUB = 20, NOT_ANY_SUB = 21, ACCESS = 22, UNSUPPORTED = -1;

    private static final Set<String> ACCESS_MODES = Set.of("read", "write", "create", "unlink");
    private static final int MAX_TERM_DEPTH = 128;

    private Domain() {}

    public static boolean match(Reader env, String model, int id, List<Object> tokens) {
        if (tokens == null || tokens.isEmpty()) return true;
        return compile(env, model, tokens).match(env, id);
    }

    /** Compiles a prefix domain once for repeated evaluation over many record ids. */
    public static Compiled compile(Reader env, String model, List<Object> tokens) {
        return compile(env, model, tokens, principalOf(env));
    }

    /**
     * Compiles a prefix domain evaluated against {@code env} for field reads while
     * {@code principal} decides access checks and comodel record rules.
     */
    public static Compiled compile(Reader env, String model, List<Object> tokens,
                                   Principal principal) {
        return compile(env, model, tokens, principal, 0);
    }

    private static Compiled compile(Reader env, String model, List<Object> tokens,
                                    Principal principal, int depth) {
        Principal p = principal == null ? Principal.UNRESTRICTED : principal;
        return new Compiled(tokens == null || tokens.isEmpty()
                ? null : parseDomain(env, model, tokens, 0, depth, p).node());
    }

    private static Principal principalOf(Reader env) {
        return env instanceof Principal p ? p : Principal.UNRESTRICTED;
    }

    public static final class Compiled {
        private final Node root;
        private Compiled(Node root) { this.root = root; }

        public boolean match(Reader env, int id) {
            return root == null || root.eval(env, id);
        }

        /** Matches using a prefetched row for local leaves, falling back to the Reader for relation paths. */
        public boolean match(Reader env, int id, Map<String, Object> row) {
            return root == null || root.evalRow(env, id, row);
        }
    }

    private interface Node {
        boolean eval(Reader env, int id);
        boolean evalRow(Reader env, int id, Map<String, Object> row);
    }
    private record ResNode(Node node, int next) {}
    private record And(Node a, Node b) implements Node {
        public boolean eval(Reader env, int id) { return a.eval(env, id) && b.eval(env, id); }
        public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            return a.evalRow(env, id, row) && b.evalRow(env, id, row);
        }
    }
    private record Or(Node a, Node b) implements Node {
        public boolean eval(Reader env, int id) { return a.eval(env, id) || b.eval(env, id); }
        public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            return a.evalRow(env, id, row) || b.evalRow(env, id, row);
        }
    }
    private record Not(Node a) implements Node {
        public boolean eval(Reader env, int id) { return !a.eval(env, id); }
        public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            return !a.evalRow(env, id, row);
        }
    }

    /**
     * Odoo normalizes adjacent terms with implicit {@code &}, so
     * {@code [A, B, C]} is {@code ['&', '&', A, B, C]} and {@code ['|', A, B, C]}
     * is {@code ['&', '|', A, B, C]}; implicit AND binds outermost.
     */
    private static ResNode parseDomain(Reader env, String model, List<Object> t, int pos,
                                       int depth, Principal principal) {
        ResNode first = parseTerm(env, model, t, pos, depth, principal);
        Node node = first.node();
        int next = first.next();
        while (next < t.size()) {
            ResNode more = parseTerm(env, model, t, next, depth, principal);
            node = new And(node, more.node());
            next = more.next();
        }
        return new ResNode(node, next);
    }

    private static ResNode parseTerm(Reader env, String model, List<Object> t, int pos, int depth,
                                     Principal principal) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        if (depth > MAX_TERM_DEPTH) throw new IllegalArgumentException("domain nesting too deep");
        Object head = t.get(pos);
        if ("&".equals(head)) {
            ResNode a = parseTerm(env, model, t, pos + 1, depth + 1, principal);
            ResNode b = parseTerm(env, model, t, a.next, depth + 1, principal);
            return new ResNode(new And(a.node(), b.node()), b.next());
        }
        if ("|".equals(head)) {
            ResNode a = parseTerm(env, model, t, pos + 1, depth + 1, principal);
            ResNode b = parseTerm(env, model, t, a.next, depth + 1, principal);
            return new ResNode(new Or(a.node(), b.node()), b.next());
        }
        if ("!".equals(head)) {
            ResNode a = parseTerm(env, model, t, pos + 1, depth + 1, principal);
            return new ResNode(new Not(a.node()), a.next());
        }
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        Object[] arr = leaf.toArray();
        String field = String.valueOf(arr[0]);
        String op = String.valueOf(arr[1]);
        Object expected = arr[2];
        int kind = opKind(op);
        if (kind == UNSUPPORTED)
            throw new IllegalArgumentException("unsupported domain operator: " + op);
        Model m = env.model(model);
        FieldDef f = m == null || field.indexOf('.') >= 0 ? null : m.fields.get(field);
        if (f != null && f.searchMethod != null)
            return new ResNode(searchLeaf(env, model, field, f.searchMethod, op, expected,
                    principal, depth), pos + 1);
        if ("child_of".equals(op) || "parent_of".equals(op)) {
            if (f == null || f.type != FieldType.MANY2ONE || !model.equals(f.comodel))
                throw new IllegalArgumentException(
                        op + " requires a self-referential many2one field: " + model + "." + field);
        }
        if (kind == ANY_SUB || kind == NOT_ANY_SUB) {
            String comodel = relationComodel(env, model, field, op);
            if (!(expected instanceof List<?> subList))
                throw new IllegalArgumentException(
                        "operator '" + op + "' requires a domain list: " + model + "." + field);
            boolean bypass = op.endsWith("!");
            Principal subPrincipal = bypass ? Principal.UNRESTRICTED : principal;
            Compiled sub = compile(env, comodel, new ArrayList<>(subList), subPrincipal, depth + 1);
            Compiled rule = null;
            if (!bypass) {
                List<Object> ruleDomain = subPrincipal.ruleDomain(comodel, "read");
                if (!ruleDomain.isEmpty())
                    rule = compile(env, comodel, ruleDomain, subPrincipal, depth + 1);
            }
            return new ResNode(new AnyNode(model, field, comodel, kind == NOT_ANY_SUB, sub, rule),
                    pos + 1);
        }
        if (kind == ACCESS) {
            if (!(expected instanceof String mode) || !ACCESS_MODES.contains(mode))
                throw new IllegalArgumentException(
                        "operator 'access' requires one of read/write/create/unlink: " + expected);
            String comodel;
            if ("id".equals(field)) {
                comodel = model;
            } else {
                FieldDef af = m == null ? null : m.fields.get(field);
                if (af == null || af.type != FieldType.MANY2ONE || af.comodel == null)
                    throw new IllegalArgumentException(
                            "operator 'access' requires a many2one field or id: " + model + "." + field);
                comodel = af.comodel;
            }
            return new ResNode(new AccessNode(model, field, comodel, mode, principal), pos + 1);
        }
        if (kind == SPATIAL) {
            if (f == null || f.type != FieldType.GEOMETRY)
                throw new IllegalArgumentException(op + " requires a GEOMETRY field: " + model + "." + field);
            expected = jodoo.core.geo.SpatialOps.operand(expected, f.srid);
        }
        if (field.indexOf('.') >= 0) {
            PropertyLeaf property = dateProperty(env, model, field, kind, op, expected);
            if (property != null) return new ResNode(property, pos + 1);
            FieldDef leafField = validateDottedPath(env, model, field);
            if (leafField != null && leafField.searchMethod != null)
                throw new IllegalArgumentException("search method is only supported for direct field leaves: "
                        + model + "." + field);
        }
        if ("display_name".equals(field))
            return new ResNode(searchLeaf(env, model, field, "_search_display_name", op, expected,
                    principal, depth), pos + 1);
        boolean simpleLocal = f != null && !f.type.isRelational()
                && (m.proxyOf(field) == null) && (!f.isComputed() || f.store);
        return new ResNode(new Leaf(model, field, kind, op, expected, simpleLocal), pos + 1);
    }

    /**
     * Odoo 20 date/datetime field-expression number properties, e.g.
     * {@code date_value.month_number}. Returns {@code null} when the dotted path
     * does not start with a DATE/DATETIME field so relation paths keep their
     * existing validation. Unknown or type-incompatible properties fail explicitly.
     */
    private static PropertyLeaf dateProperty(Reader env, String model, String path,
                                             int kind, String op, Object expected) {
        Model m = env.model(model);
        if (m == null) return null;
        int dot = path.indexOf('.');
        if (dot <= 0) return null;
        String base = path.substring(0, dot);
        String prop = path.substring(dot + 1);
        FieldDef f = m.fields.get(base);
        if (f == null || (f.type != FieldType.DATE && f.type != FieldType.DATETIME)) return null;
        if (prop.isEmpty() || prop.indexOf('.') >= 0 || !Temporal.isProperty(prop))
            throw new IllegalArgumentException("unknown date property " + prop
                    + " in domain path " + model + "." + path);
        if (!Temporal.supports(f.type, prop))
            throw new IllegalArgumentException("date property " + prop
                    + " is not supported for " + f.type + " field " + model + "." + base);
        return new PropertyLeaf(model, base, f.type, prop, kind, op, expected);
    }

    /** Resolves a relational field path to its final comodel or fails explicitly. */
    private static String relationComodel(Reader env, String model, String field, String op) {
        if (field == null || field.isBlank())
            throw new IllegalArgumentException(
                    "operator '" + op + "' requires a relational field path: " + model + "." + field);
        String[] parts = field.split("\\.", -1);
        if (parts.length > Store.MAX_DOT_HOPS)
            throw new IllegalArgumentException(
                    "operator '" + op + "' relation path exceeds " + Store.MAX_DOT_HOPS
                            + " hops: " + model + "." + field);
        String current = model;
        for (String part : parts) {
            Model m = env.model(current);
            FieldDef f = part.isEmpty() || m == null ? null : m.fields.get(part);
            if (f == null || !f.type.isRelational() || f.comodel == null)
                throw new IllegalArgumentException(
                        "operator '" + op + "' requires a relational field path: " + model + "." + field);
            current = f.comodel;
        }
        return current;
    }

    /**
     * Validates a dotted domain path against composed metadata before evaluation.
     * Intermediate segments must be relational fields with a known model comodel
     * (stored, related and proxy fields are all traversable through the ORM);
     * the final segment must name a field or the implicit {@code id} on the final
     * model. Paths longer than {@link Store#MAX_DOT_HOPS} relation hops fail
     * explicitly, bounding correlated subquery depth and recursive traversal.
     */
    private static FieldDef validateDottedPath(Reader env, String model, String field) {
        String[] parts = field.split("\\.", -1);
        int hops = parts.length - 1;
        if (hops > Store.MAX_DOT_HOPS)
            throw new IllegalArgumentException("dotted path exceeds " + Store.MAX_DOT_HOPS
                    + " relation hops: " + model + "." + field);
        for (String part : parts)
            if (part == null || part.isBlank())
                throw new IllegalArgumentException("invalid dotted path: " + model + "." + field);
        Model current = env.model(model);
        if (current == null) return null;
        for (int i = 0; i < parts.length; i++) {
            String seg = parts[i];
            boolean leaf = i == parts.length - 1;
            FieldDef f = current.fields.get(seg);
            if (leaf) {
                if (f == null && !"id".equals(seg) && !"display_name".equals(seg))
                    throw new IllegalArgumentException("unknown field " + seg
                            + " in domain path " + model + "." + field);
                return f;
            }
            if (f == null)
                throw new IllegalArgumentException("unknown field " + seg
                        + " in domain path " + model + "." + field);
            if ("id".equals(seg) || !f.type.isRelational() || f.comodel == null)
                throw new IllegalArgumentException("dotted path segment is not relational: "
                        + current.name + "." + seg + " in domain path " + model + "." + field);
            Model next = env.model(f.comodel);
            if (next == null)
                throw new IllegalArgumentException("unknown comodel " + f.comodel + " for "
                        + current.name + "." + seg + " in domain path " + model + "." + field);
            current = next;
        }
        return null;
    }

    /** Compiles a field {@code searchMethod} result into a predicate on the same model. */
    private static Node searchLeaf(Reader env, String model, String field, String method,
                                   String op, Object expected, Principal principal, int depth) {
        List<Object> domain = env.searchDomain(model, method, op, expected);
        if (domain == null)
            throw new IllegalArgumentException("search method " + model + "." + method
                    + " must return a domain list");
        Compiled compiled = compile(env, model, domain, principal, depth + 1);
        return new SearchLeaf(model, field, method, compiled);
    }

    /** Predicate returned by a field search method; evaluates its returned domain exactly. */
    private record SearchLeaf(String model, String field, String method, Compiled sub) implements Node {
        @Override public boolean eval(Reader env, int id) { return sub.match(env, id); }
        @Override public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            return sub.match(env, id);
        }
    }

    /** True when any direct leaf names a field whose search method replaces its predicate. */
    public static boolean usesSearchMethod(Model m, List<Object> tokens) {
        if (m == null || tokens == null) return false;
        for (Object token : tokens) {
            if (!(token instanceof Collection<?> leaf) || leaf.size() != 3) continue;
            Object field = leaf.iterator().next();
            if (!(field instanceof String name) || name.indexOf('.') >= 0) continue;
            if ("display_name".equals(name)) return true;
            FieldDef f = m.fields.get(name);
            if (f != null && f.searchMethod != null) return true;
        }
        return false;
    }

    /**
     * Nested {@code any}/{@code not any}/{@code any!}/{@code not any!} leaf: evaluates
     * the subdomain on the comodel records reached through the relation path, applying
     * comodel record rules unless the {@code !} variant bypasses them.
     */
    private static final class AnyNode implements Node {
        private final String model, field, comodel;
        private final boolean negated;
        private final Compiled subdomain, rule;
        private Set<Integer> known;

        AnyNode(String model, String field, String comodel, boolean negated,
                Compiled subdomain, Compiled rule) {
            this.model = model;
            this.field = field;
            this.comodel = comodel;
            this.negated = negated;
            this.subdomain = subdomain;
            this.rule = rule;
        }

        @Override public boolean eval(Reader env, int id) {
            List<Object> targets = Values.path(env, model, id, field);
            boolean matched = false;
            if (!targets.isEmpty()) {
                Set<Integer> existing = knownIds(env);
                for (Object target : targets) {
                    if (!(target instanceof Integer tid) || !existing.contains(tid)) continue;
                    if (subdomain.match(env, tid) && (rule == null || rule.match(env, tid))) {
                        matched = true;
                        break;
                    }
                }
            }
            return negated != matched;
        }

        @Override public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            return eval(env, id);
        }

        private Set<Integer> knownIds(Reader env) {
            if (known == null) known = new HashSet<>(env.ids(comodel));
            return known;
        }
    }

    /** {@code [field, 'access', mode]} leaf: checks caller access on the referenced record. */
    private static final class AccessNode implements Node {
        private final String model, field, comodel, mode;
        private final Principal principal;

        AccessNode(String model, String field, String comodel, String mode, Principal principal) {
            this.model = model;
            this.field = field;
            this.comodel = comodel;
            this.mode = mode;
            this.principal = principal;
        }

        @Override public boolean eval(Reader env, int id) {
            int target;
            if ("id".equals(field)) {
                target = id;
            } else {
                List<Integer> refs = Values.idsOf(env.read(model, id, field));
                if (refs.isEmpty()) return false;
                target = refs.get(0);
            }
            return principal.hasAccess(comodel, target, mode);
        }

        @Override public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            return eval(env, id);
        }
    }

    private record Leaf(String model, String field, int kind, String op,
                        Object expected, boolean simpleLocal) implements Node {
        public boolean eval(Reader env, int id) {
            if (kind == CHILD_OF || kind == PARENT_OF)
                return hierarchy(env, model, field, kind, expected).contains(id);
            if (simpleLocal) {
                Object v = env.read(model, id, field);
                return matchOne(kind, op, v, null, expected);
            }
            return matchList(kind, op, Values.path(env, model, id, field), expected);
        }
        public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            if (simpleLocal) {
                return matchOne(kind, op, row == null ? null : row.get(field), null, expected);
            }
            return eval(env, id);
        }
    }

    /** Numeric date/datetime property leaf evaluated in the context timezone. */
    private record PropertyLeaf(String model, String field, FieldType type, String property,
                                int kind, String op, Object expected) implements Node {
        @Override public boolean eval(Reader env, int id) {
            return evalValue(env, env.read(model, id, field));
        }

        @Override public boolean evalRow(Reader env, int id, Map<String, Object> row) {
            Object raw = row != null && row.containsKey(field)
                    ? row.get(field) : env.read(model, id, field);
            return evalValue(env, raw);
        }

        private boolean evalValue(Reader env, Object raw) {
            Object value = Temporal.property(type, raw, property, Temporal.zone(env.context()));
            return matchOne(kind, op, value, null, expected);
        }
    }

    /** Odoo child_of / parent_of closure over a self-referential many2one chain, cycle-safe. */
    private static Set<Integer> hierarchy(Reader env, String model, String field,
                                          int kind, Object expected) {
        Set<Integer> roots = new HashSet<>();
        for (Object v : asList(expected)) {
            if (v == null) continue;
            try { roots.add((int) Values.num(v)); } catch (Exception ignored) { }
        }
        List<Integer> all = env.ids(model);
        Set<Integer> known = new HashSet<>(all);
        Set<Integer> out = new HashSet<>();
        Model def = env.model(model);
        String parentField = def == null || def.parentName == null || def.parentName.isBlank()
                ? "parent_id" : def.parentName;
        boolean parentStore = def != null
                && field.equals(parentField)
                && def.fields.containsKey("parent_path")
                && def.fields.get("parent_path").type == FieldType.CHAR
                && def.fields.containsKey(parentField)
                && def.fields.get(parentField).type == FieldType.MANY2ONE
                && model.equals(def.fields.get(parentField).comodel)
                && (def.parentStore || "parent_id".equals(parentField));
        if (parentStore) {
            List<String> anchors = new ArrayList<>();
            int liveRoots = 0;
            for (int root : roots) {
                if (!known.contains(root)) continue;
                liveRoots++;
                out.add(root);
                Object p = env.read(model, root, "parent_path");
                if (p != null && !String.valueOf(p).isBlank()) anchors.add(String.valueOf(p));
            }
            if (anchors.size() == liveRoots) {
                for (int id : all) {
                    if (out.contains(id)) continue;
                    Object raw = env.read(model, id, "parent_path");
                    String path = raw == null ? "" : String.valueOf(raw);
                    if (path.isBlank()) continue;
                    for (String anchor : anchors) {
                        boolean hit = kind == CHILD_OF ? path.startsWith(anchor) : anchor.startsWith(path);
                        if (hit) { out.add(id); break; }
                    }
                }
                return out;
            }
            out.clear();
        }
        Map<Integer, List<Integer>> children = new HashMap<>();
        Map<Integer, Integer> parent = new HashMap<>();
        for (int id : all) {
            List<Integer> refs = Values.idsOf(env.read(model, id, field));
            if (!refs.isEmpty()) {
                parent.put(id, refs.get(0));
                children.computeIfAbsent(refs.get(0), k -> new ArrayList<>()).add(id);
            }
        }
        Deque<Integer> queue = new ArrayDeque<>();
        for (int root : roots)
            if (known.contains(root) && out.add(root)) queue.add(root);
        while (!queue.isEmpty()) {
            int cur = queue.poll();
            if (kind == CHILD_OF) {
                for (int child : children.getOrDefault(cur, List.of()))
                    if (out.add(child)) queue.add(child);
            } else {
                Integer up = parent.get(cur);
                if (up != null && known.contains(up) && out.add(up)) queue.add(up);
            }
        }
        return out;
    }

    private static boolean matchList(int kind, String op, List<Object> vals, Object expected) {
        boolean negated = kind == NONE_EQ || kind == NONE_IN
                || kind == NONE_LIKE || kind == NONE_ILIKE
                || kind == NONE_EQ_LIKE || kind == NONE_EQ_ILIKE;
        for (Object v : vals) {
            if (matchOne(kind, op, v, vals, expected) != negated) return !negated;
        }
        return negated;
    }

    /** With {@code vals == null} evaluates a single possibly-null local value. */
    private static boolean matchOne(int kind, String op, Object v, List<Object> vals, Object expected) {
        return switch (kind) {
            case ANY_EQ -> v == null ? expected == null : eq(v, expected);
            case NONE_EQ -> v == null ? expected != null : !eq(v, expected);
            case GT -> v != null && cmp(v, expected) > 0;
            case GE -> v != null && cmp(v, expected) >= 0;
            case LT -> v != null && cmp(v, expected) < 0;
            case LE -> v != null && cmp(v, expected) <= 0;
            case ANY_IN -> contains(asList(expected), v);
            case NONE_IN -> !contains(asList(expected), v);
            case ANY_LIKE -> v != null && like(v, expected, false, false);
            case NONE_LIKE -> v == null || !like(v, expected, false, false);
            case ANY_ILIKE -> v != null && like(v, expected, true, false);
            case NONE_ILIKE -> v == null || !like(v, expected, true, false);
            case ANY_EQ_LIKE -> v != null && exactLike(v, expected, false);
            case NONE_EQ_LIKE -> v == null || !exactLike(v, expected, false);
            case ANY_EQ_ILIKE -> v != null && exactLike(v, expected, true);
            case NONE_EQ_ILIKE -> v == null || !exactLike(v, expected, true);
            case BOOL_OR_EQ -> !Values.bool(expected)
                    || (vals == null ? v != null && eq(v, expected)
                        : matchList(ANY_EQ, op, vals, expected));
            case SPATIAL -> spatialMatch(op, v, expected);
            default -> throw new IllegalArgumentException("unsupported domain operator: " + op);
        };
    }

    private static boolean spatialMatch(String op, Object v, Object expected) {
        if (v == null || !(expected instanceof jodoo.core.geo.SpatialOps.Operand operand)) return false;
        jodoo.core.geo.GeoGeometry g;
        try { g = jodoo.core.geo.GeoGeometry.parse(v, operand.geometry().srid()); }
        catch (IllegalArgumentException e) { return false; }
        jodoo.core.geo.SpatialOps ops = jodoo.core.geo.SpatialOps.DEFAULT;
        jodoo.core.geo.GeoGeometry other = operand.geometry();
        return switch (op) {
            case "geo_intersects" -> ops.intersects(g, other);
            case "geo_within" -> ops.within(g, other);
            case "geo_contains" -> ops.contains(g, other);
            case "geo_distance_lt", "geo_distance_less" -> operand.distance() != null
                    && ops.distance(g, other) < operand.distance();
            case "geo_distance_gt", "geo_distance_greater" -> operand.distance() != null
                    && ops.distance(g, other) > operand.distance();
            default -> throw new IllegalArgumentException("unsupported spatial operator: " + op);
        };
    }

    private static boolean contains(Collection<?> expected, Object v) {
        for (Object e : expected) if (eq(v, e)) return true;
        return false;
    }

    private static Collection<?> asList(Object v) {
        if (v instanceof Collection<?> c) return c;
        return java.util.Collections.singletonList(v);
    }

    private static int opKind(String op) {
        return switch (op) {
            case "=", "==" -> ANY_EQ;
            case "!=", "<>" -> NONE_EQ;
            case ">" -> GT;
            case ">=" -> GE;
            case "<" -> LT;
            case "<=" -> LE;
            case "in" -> ANY_IN;
            case "not in" -> NONE_IN;
            case "like" -> ANY_LIKE;
            case "not like" -> NONE_LIKE;
            case "ilike" -> ANY_ILIKE;
            case "not ilike" -> NONE_ILIKE;
            case "=like" -> ANY_EQ_LIKE;
            case "not =like" -> NONE_EQ_LIKE;
            case "=ilike" -> ANY_EQ_ILIKE;
            case "not =ilike" -> NONE_EQ_ILIKE;
            case "=?" -> BOOL_OR_EQ;
            case "any", "any!" -> ANY_SUB;
            case "not any", "not any!" -> NOT_ANY_SUB;
            case "access" -> ACCESS;
            case "child_of" -> CHILD_OF;
            case "parent_of" -> PARENT_OF;
            case "geo_intersects", "geo_within", "geo_contains",
                    "geo_distance_lt", "geo_distance_less",
                    "geo_distance_gt", "geo_distance_greater" -> SPATIAL;
            default -> UNSUPPORTED;
        };
    }

    /** Odoo ilike/like: substring match, or SQL-style % and _ wildcards when present. */
    private static boolean like(Object value, Object expected, boolean insensitive, boolean negated) {
        if (value == null) return negated;
        String text = insensitive ? value.toString().toLowerCase(Locale.ROOT) : value.toString();
        String pat = String.valueOf(expected);
        if (insensitive) pat = pat.toLowerCase(Locale.ROOT);
        boolean matched = pat.contains("%") || pat.contains("_")
                ? wildcardMatch(text, pat) : text.contains(pat);
        return negated != matched;
    }

    /** Odoo =like/=ilike: whole-value pattern match without implicit substring wrapping. */
    private static boolean exactLike(Object value, Object expected, boolean insensitive) {
        String text = insensitive ? value.toString().toLowerCase(Locale.ROOT) : value.toString();
        String pat = String.valueOf(expected);
        if (insensitive) pat = pat.toLowerCase(Locale.ROOT);
        return wildcardMatch(text, pat);
    }

    private static boolean wildcardMatch(String text, String pat) {
        StringBuilder rx = new StringBuilder("^");
        for (char c : pat.toCharArray()) {
            if (c == '%') rx.append(".*");
            else if (c == '_') rx.append('.');
            else rx.append(Pattern.quote(String.valueOf(c)));
        }
        rx.append('$');
        return Pattern.compile(rx.toString(), Pattern.DOTALL).matcher(text).matches();
    }

    private static boolean eq(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (a instanceof Number || b instanceof Number) {
            try { return Double.compare(Values.num(a), Values.num(b)) == 0; }
            catch (Exception ignored) {}
        }
        return a.equals(b);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static int cmp(Object a, Object b) {
        if (a == null || b == null) return -1;
        if (a instanceof Number || b instanceof Number) return Double.compare(Values.num(a), Values.num(b));
        if (a instanceof Comparable c && a.getClass().isInstance(b)) return c.compareTo(b);
        return a.toString().compareTo(b.toString());
    }

    /**
     * Returns a superset of ids that may match an indexed prefix domain, or {@code null}
     * when no indexed equality leaf applies. Only top-level {@code &} conjuncts of
     * {@code =}, {@code ==}, {@code =?} and {@code in} leaves on local stored fields
     * are used; every candidate is still checked with {@link #match}.
     */
    public static Set<Integer> candidates(Store store, String model, List<Object> tokens) {
        if (store == null || model == null || tokens == null || tokens.isEmpty()) return null;
        return parseDomainCandidates(store, model, tokens, 0).ids;
    }

    /**
     * Extracts a bounded DNF of AND branches from a prefix domain (AND/OR/NOT) for
     * parameterised SQL candidate pushdown. Only stored local fields with scalar
     * expected values are converted; NOT, dot paths, {@code parent_of} and
     * unsupported leaves widen the candidate set by setting {@code exact=false},
     * as does exceeding the branch budget. {@code child_of} over a materialized
     * {@code parent_path} narrows through bound prefix anchors but stays inexact.
     * Invalid domains return {@code null} so the caller's normal {@link #compile}
     * reports the error.
     */
    public static Store.CandidateSpec candidateSpec(Reader env, String model, List<Object> tokens) {
        if (tokens == null || tokens.isEmpty())
            return new Store.CandidateSpec(List.of(), true);
        try {
            SpecRes res = parseCandidateSpec(env, model, tokens, 0);
            boolean exact = res.exact && res.next == tokens.size() && !widening(res.branches);
            List<List<Store.Leaf>> branches = res.branches;
            List<Store.Leaf> conjuncts = branches.size() == 1 ? branches.get(0) : List.of();
            return new Store.CandidateSpec(conjuncts, exact, branches);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static final int MAX_PREFIXES_PER_ROOT = 16;
    private static final int MAX_CANDIDATE_BRANCHES = 32;
    private static final List<List<Store.Leaf>> WIDEN = List.of(List.of());

    private record SpecRes(List<List<Store.Leaf>> branches, boolean exact, int next) {}

    private static boolean widening(List<List<Store.Leaf>> branches) {
        return branches.size() == 1 && branches.get(0).isEmpty();
    }

    /**
     * Conjoins candidate specs, e.g. a user domain with an implicit record rule.
     * Either spec may widen the candidate set; exactness is preserved only when
     * both sides are exact and the DNF stayed within the branch budget.
     */
    public static Store.CandidateSpec andSpecs(Store.CandidateSpec a, Store.CandidateSpec b) {
        if (a == null || b == null) return null;
        List<List<Store.Leaf>> branches = andBranches(a.branches(), b.branches());
        boolean exact = a.exact() && b.exact() && !widening(branches);
        return new Store.CandidateSpec(
                branches.size() == 1 ? branches.get(0) : List.of(), exact, branches);
    }

    private static List<List<Store.Leaf>> andBranches(List<List<Store.Leaf>> a,
                                                       List<List<Store.Leaf>> b) {
        List<List<Store.Leaf>> out = new ArrayList<>();
        for (List<Store.Leaf> x : a) {
            for (List<Store.Leaf> y : b) {
                if (x.isEmpty()) { out.add(y); continue; }
                if (y.isEmpty()) { out.add(x); continue; }
                List<Store.Leaf> merged = new ArrayList<>(x);
                merged.addAll(y);
                out.add(List.copyOf(merged));
            }
            if (out.size() > MAX_CANDIDATE_BRANCHES) return WIDEN;
        }
        return out;
    }

    private static List<List<Store.Leaf>> orBranches(List<List<Store.Leaf>> a,
                                                      List<List<Store.Leaf>> b) {
        for (List<Store.Leaf> x : a) if (x.isEmpty()) return WIDEN;
        for (List<Store.Leaf> y : b) if (y.isEmpty()) return WIDEN;
        List<List<Store.Leaf>> out = new ArrayList<>(a);
        out.addAll(b);
        return out.size() > MAX_CANDIDATE_BRANCHES ? WIDEN : out;
    }

    private static SpecRes parseCandidateSpec(Reader env, String model, List<Object> t, int pos) {
        SpecRes first = parseCandidateTerm(env, model, t, pos, 0);
        List<List<Store.Leaf>> branches = first.branches;
        boolean exact = first.exact;
        int next = first.next;
        while (next < t.size()) {
            SpecRes more = parseCandidateTerm(env, model, t, next, 0);
            branches = andBranches(branches, more.branches);
            exact &= more.exact && !widening(branches);
            next = more.next;
        }
        return new SpecRes(branches, exact, next);
    }

    private static SpecRes parseCandidateTerm(Reader env, String model, List<Object> t,
                                              int pos, int depth) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        if (depth > MAX_TERM_DEPTH) throw new IllegalArgumentException("domain nesting too deep");
        Object head = t.get(pos);
        if ("&".equals(head)) {
            SpecRes a = parseCandidateTerm(env, model, t, pos + 1, depth + 1);
            SpecRes b = parseCandidateTerm(env, model, t, a.next, depth + 1);
            List<List<Store.Leaf>> branches = andBranches(a.branches, b.branches);
            return new SpecRes(branches, a.exact && b.exact && !widening(branches), b.next);
        }
        if ("|".equals(head)) {
            SpecRes a = parseCandidateTerm(env, model, t, pos + 1, depth + 1);
            SpecRes b = parseCandidateTerm(env, model, t, a.next, depth + 1);
            List<List<Store.Leaf>> branches = orBranches(a.branches, b.branches);
            return new SpecRes(branches, a.exact && b.exact && !widening(branches), b.next);
        }
        if ("!".equals(head))
            return new SpecRes(WIDEN, false, skip(t, pos, depth + 1));
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        Object[] arr = leaf.toArray();
        List<List<Store.Leaf>> hierarchy = hierarchyCandidate(env, model,
                String.valueOf(arr[0]), String.valueOf(arr[1]), arr[2]);
        if (hierarchy != null) return new SpecRes(hierarchy, false, pos + 1);
        Store.Leaf converted = candidateLeaf(env, model,
                String.valueOf(arr[0]), String.valueOf(arr[1]), arr[2]);
        return new SpecRes(converted == null ? WIDEN : List.of(List.of(converted)),
                converted != null && converted.exact(), pos + 1);
    }

    /**
     * Candidate branches for {@code child_of} / {@code parent_of} over a materialized
     * {@code parent_path}. For {@code child_of}, every live root contributes its own
     * path as a bound prefix anchor; a root row matches its own anchor, so the prefix
     * disjunction narrows exactly like {@link #hierarchy}. For {@code parent_of}, the
     * ancestors of a root are exactly the slash-terminated prefixes of its path, so each
     * prefix becomes a bound equality branch. Returns {@code null} (widening) when the
     * hierarchy is not materialized, a root is missing or carries no usable path, the
     * anchor or prefix budget is exceeded, or the operator is neither hierarchy op.
     * Leaves are never exact, so LIMIT/OFFSET is never pushed and exact evaluation still
     * enforces ACL.
     */
    private static List<List<Store.Leaf>> hierarchyCandidate(Reader env, String model,
                                                             String field, String op,
                                                             Object expected) {
        if (!"child_of".equals(op) && !"parent_of".equals(op)) return null;
        Model m = env.model(model);
        if (m == null) return null;
        String parentField = m.parentName == null || m.parentName.isBlank()
                ? "parent_id" : m.parentName;
        if (!field.equals(parentField)) return null;
        FieldDef path = m.fields.get("parent_path");
        FieldDef parent = m.fields.get(parentField);
        if (path == null || path.type != FieldType.CHAR || m.proxyOf("parent_path") != null
                || (path.isComputed() && !path.store)) return null;
        if (parent == null || parent.type != FieldType.MANY2ONE
                || !model.equals(parent.comodel)) return null;
        if (!m.parentStore && !"parent_id".equals(parentField)) return null;
        List<Integer> roots = new ArrayList<>();
        for (Object v : asList(expected)) {
            if (v == null) continue;
            int id;
            try { id = (int) Values.num(v); } catch (RuntimeException e) { return null; }
            if (!roots.contains(id)) roots.add(id);
        }
        if (roots.isEmpty() || roots.size() > MAX_CANDIDATE_BRANCHES) return null;
        List<List<Store.Leaf>> branches = new ArrayList<>();
        try {
            for (int root : roots) {
                Object raw = env.read(model, root, "parent_path");
                String anchor = raw == null ? "" : String.valueOf(raw);
                if (anchor.isBlank() || anchor.length() > 512) return null;
                if ("child_of".equals(op)) {
                    branches.add(List.of(new Store.Leaf("parent_path", "startswith", anchor, false)));
                } else {
                    // Ancestors of root are exactly the slash-terminated prefixes of its path.
                    int prefixes = 0;
                    for (int slash = anchor.indexOf('/'); slash >= 0 && slash < anchor.length();
                            slash = anchor.indexOf('/', slash + 1)) {
                        String prefix = anchor.substring(0, slash + 1);
                        branches.add(List.of(new Store.Leaf("parent_path", "=", prefix, false)));
                        prefixes++;
                        if (prefixes > MAX_PREFIXES_PER_ROOT
                                || branches.size() > MAX_CANDIDATE_BRANCHES) return null;
                    }
                    if (prefixes == 0) return null;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return branches;
    }

    private static Store.Leaf candidateLeaf(Reader env, String model,
                                            String field, String op, Object expected) {
        if ("id".equals(field)) return null;
        if (field.indexOf('.') >= 0)
            return dotPathCandidate(env, model, field, op, expected);
        Model m = env.model(model);
        FieldDef f = m == null ? null : m.fields.get(field);
        if (f != null && f.searchMethod != null) return null;
        boolean simpleLocal = f != null && !f.type.isRelational()
                && (m.proxyOf(field) == null) && (!f.isComputed() || f.store);
        if (!simpleLocal) return null;
        Store.Leaf scalar = scalarLeaf(field, op, expected);
        if (scalar != null) return scalar;
        return switch (op) {
            case "geo_intersects", "geo_within", "geo_contains",
                    "geo_distance_lt", "geo_distance_less",
                    "geo_distance_gt", "geo_distance_greater" -> {
                if (f == null || f.type != FieldType.GEOMETRY) yield null;
                yield spatialCandidate(f, op, expected);
            }
            default -> null;
        };
    }

    /** Converts a scalar operator on a stored local field into a candidate leaf. */
    private static Store.Leaf scalarLeaf(String field, String op, Object expected) {
        return switch (op) {
            case "=", "==", "!=", "<>", ">", ">=", "<", "<=" ->
                    scalar(expected) ? new Store.Leaf(field, op, expected) : null;
            case "=?" -> Values.bool(expected)
                    ? new Store.Leaf(field, "=", expected)
                    : new Store.Leaf(field, "always", null);
            case "in", "not in" -> {
                Collection<?> vals = expected instanceof Collection<?> c ? c : List.of(expected);
                if (vals.isEmpty()) yield null;
                boolean ok = true;
                for (Object v : vals) ok &= scalar(v);
                yield ok ? new Store.Leaf(field, op, List.copyOf(vals)) : null;
            }
            case "like", "ilike", "not like", "not ilike" -> expected instanceof CharSequence p
                    && p.length() <= 512
                    // Locale-dependent LOWER in PostgreSQL may differ from Java Locale.ROOT,
                    // so SQL LIKE is a narrowing filter but never drives LIMIT/OFFSET pushdown.
                    ? new Store.Leaf(field, op, p.toString(), false) : null;
            default -> null;
        };
    }

    /**
     * Correlated-subquery candidate for a dotted path over stored {@code many2one}
     * hops, e.g. {@code ('partner_id.country_id.name', '=', 'BE')}. Each hop is
     * bound to its declared comodel; only stored local fields are followed, and
     * the leaf is always marked {@code exact=false} so LIMIT/OFFSET is never pushed.
     */
    private static Store.Leaf dotPathCandidate(Reader env, String model,
                                               String field, String op, Object expected) {
        String[] parts = field.split("\\.", -1);
        if (parts.length < 2 || parts.length - 1 > Store.MAX_DOT_HOPS) return null;
        for (String part : parts) if (part == null || part.isBlank()) return null;
        List<String> path = new ArrayList<>();
        List<String> comodels = new ArrayList<>();
        Model current = env.model(model);
        if (current == null) return null;
        for (int i = 0; i < parts.length - 1; i++) {
            String hop = parts[i];
            FieldDef hf = current.fields.get(hop);
            if (hf == null || hf.type != FieldType.MANY2ONE || hf.comodel == null
                    || (hf.isComputed() && !hf.store) || current.proxyOf(hop) != null)
                return null;
            Model next = env.model(hf.comodel);
            if (next == null) return null;
            path.add(hop);
            comodels.add(hf.comodel);
            current = next;
        }
        String leafField = parts[parts.length - 1];
        FieldDef f = current.fields.get(leafField);
        if (f == null || f.type.isRelational() || "id".equals(leafField)
                || f.searchMethod != null
                || (f.isComputed() && !f.store) || current.proxyOf(leafField) != null)
            return null;
        Store.Leaf scalar = scalarLeaf(leafField, op, expected);
        return scalar == null ? null
                : new Store.Leaf(scalar.field(), scalar.op(), scalar.expected(),
                        false, List.copyOf(path), List.copyOf(comodels));
    }

    /**
     * Resolves a dotted order path over stored {@code many2one} hops into a
     * correlated-subquery ORDER BY term; returns {@code null} when the path is
     * not a stored local scalar expression so Java ordering stays authoritative.
     */
    public static Store.OrderBy dotPathOrder(Reader env, String model, String path, boolean desc) {
        String[] parts = path == null ? new String[0] : path.split("\\.", -1);
        if (parts.length < 2 || parts.length - 1 > Store.MAX_DOT_HOPS) return null;
        for (String part : parts) if (part == null || part.isBlank()) return null;
        List<String> hops = new ArrayList<>();
        List<String> comodels = new ArrayList<>();
        Model current = env.model(model);
        if (current == null) return null;
        for (int i = 0; i < parts.length - 1; i++) {
            String hop = parts[i];
            FieldDef hf = current.fields.get(hop);
            if (hf == null || hf.type != FieldType.MANY2ONE || hf.comodel == null
                    || (hf.isComputed() && !hf.store) || current.proxyOf(hop) != null)
                return null;
            Model next = env.model(hf.comodel);
            if (next == null) return null;
            hops.add(hop);
            comodels.add(hf.comodel);
            current = next;
        }
        String leafField = parts[parts.length - 1];
        FieldDef f = current.fields.get(leafField);
        if (f == null || f.type.isRelational() || "id".equals(leafField)
                || (f.isComputed() && !f.store) || current.proxyOf(leafField) != null)
            return null;
        boolean numeric = switch (f.type) {
            case INTEGER, FLOAT, MONETARY, BOOLEAN -> true;
            default -> false;
        };
        return new Store.OrderBy(leafField, desc, numeric, List.copyOf(hops), List.copyOf(comodels));
    }

    /** Bounding-box candidate for a spatial leaf; never exact enough to drive LIMIT pushdown. */
    private static Store.Leaf spatialCandidate(FieldDef f, String op, Object expected) {
        jodoo.core.geo.SpatialOps.Operand operand;
        try { operand = jodoo.core.geo.SpatialOps.operand(expected, f.srid); }
        catch (IllegalArgumentException e) { return null; }
        jodoo.core.geo.GeoGeometry.Bbox b = operand.geometry().bbox();
        if ("geo_distance_lt".equals(op) || "geo_distance_less".equals(op)) {
            if (operand.distance() == null) return null;
            b = expandBbox(b, operand.distance(), f.srid);
        } else if ("geo_distance_gt".equals(op) || "geo_distance_greater".equals(op)) {
            return null; // wide open: cannot narrow with a finite bbox
        }
        return new Store.Leaf(f.name, "geo_bbox", b, false);
    }

    private static jodoo.core.geo.GeoGeometry.Bbox expandBbox(
            jodoo.core.geo.GeoGeometry.Bbox b, double metres, int srid) {
        if (srid == jodoo.core.geo.GeoGeometry.DEFAULT_SRID) {
            double lat = Math.max(1, Math.max(Math.abs(b.minY()), Math.abs(b.maxY())));
            double dLat = Math.min(180, metres / 111_320.0);
            double dLon = Math.min(180, metres / (111_320.0 * Math.max(0.01, Math.cos(Math.toRadians(lat)))));
            return new jodoo.core.geo.GeoGeometry.Bbox(
                    Math.max(-180, b.minX() - dLon), Math.max(-90, b.minY() - dLat),
                    Math.min(180, b.maxX() + dLon), Math.min(90, b.maxY() + dLat));
        }
        return new jodoo.core.geo.GeoGeometry.Bbox(
                b.minX() - metres, b.minY() - metres, b.maxX() + metres, b.maxY() + metres);
    }

    /**
     * Intersects spatial-index candidate ids for top-level AND spatial leaves.
     * Returns {@code null} when no spatial leaf applies or a branch widened.
     */
    public static Set<Integer> spatialCandidates(jodoo.core.geo.SpatialIndex index,
                                                  String model, List<Object> tokens) {
        if (index == null || model == null || tokens == null || tokens.isEmpty()) return null;
        try {
            SpatialRes res = collectSpatial(index, model, tokens, 0, 0);
            return res.next == tokens.size() ? res.ids : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private record SpatialRes(Set<Integer> ids, int next) {}

    private static SpatialRes collectSpatial(jodoo.core.geo.SpatialIndex index, String model,
                                             List<Object> t, int pos, int depth) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        if (depth > MAX_TERM_DEPTH) throw new IllegalArgumentException("domain nesting too deep");
        Object head = t.get(pos);
        if ("&".equals(head)) {
            SpatialRes a = collectSpatial(index, model, t, pos + 1, depth + 1);
            SpatialRes b = collectSpatial(index, model, t, a.next, depth + 1);
            return new SpatialRes(intersect(a.ids, b.ids), b.next);
        }
        if ("|".equals(head) || "!".equals(head))
            return new SpatialRes(null, skip(t, pos, depth + 1));
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        Object[] arr = leaf.toArray();
        String field = String.valueOf(arr[0]);
        String op = String.valueOf(arr[1]);
        if (opKind(op) != SPATIAL || field.indexOf('.') >= 0)
            return new SpatialRes(null, pos + 1);
        Model m = indexModel(index, model);
        FieldDef f = m == null ? null : m.fields.get(field);
        if (f == null || f.type != FieldType.GEOMETRY) return new SpatialRes(null, pos + 1);
        Store.Leaf candidate = spatialCandidate(f, op, arr[2]);
        if (candidate == null) return new SpatialRes(null, pos + 1);
        jodoo.core.geo.GeoGeometry.Bbox b = jodoo.core.geo.GeoGeometry.Bbox.from(candidate.expected());
        return new SpatialRes(index.candidates(model, field, b), pos + 1);
    }

    /** Registry is optional on the index SPI; when absent, candidate narrowing widens. */
    private static Model indexModel(jodoo.core.geo.SpatialIndex index, String model) {
        if (index instanceof jodoo.core.geo.SpatialIndex.GridSpatialIndex grid)
            return grid.registry() == null ? null : grid.registry().model(model);
        return null;
    }

    private static boolean scalar(Object v) {
        return v instanceof Number || v instanceof Boolean || v instanceof CharSequence;
    }

    private static Res2 parseDomainCandidates(Store store, String model, List<Object> t, int pos) {
        Res2 first = parseCandidateTerm(store, model, t, pos, 0);
        Set<Integer> ids = first.ids;
        int next = first.next();
        while (next < t.size()) {
            Res2 more = parseCandidateTerm(store, model, t, next, 0);
            ids = intersect(ids, more.ids);
            next = more.next();
        }
        return new Res2(ids, next);
    }

    private static Res2 parseCandidateTerm(Store store, String model, List<Object> t,
                                           int pos, int depth) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        if (depth > MAX_TERM_DEPTH) throw new IllegalArgumentException("domain nesting too deep");
        Object head = t.get(pos);
        if ("&".equals(head)) {
            Res2 a = parseCandidateTerm(store, model, t, pos + 1, depth + 1);
            Res2 b = parseCandidateTerm(store, model, t, a.next(), depth + 1);
            return new Res2(intersect(a.ids, b.ids), b.next());
        }
        if ("|".equals(head) || "!".equals(head))
            return new Res2(null, skip(t, pos, depth + 1));
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        Object[] arr = leaf.toArray();
        return new Res2(indexedLeaf(store, model,
                String.valueOf(arr[0]), String.valueOf(arr[1]), arr[2]), pos + 1);
    }

    private static int skip(List<Object> t, int pos, int depth) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        if (depth > MAX_TERM_DEPTH) throw new IllegalArgumentException("domain nesting too deep");
        Object head = t.get(pos);
        if ("&".equals(head) || "|".equals(head)) {
            int a = skip(t, pos + 1, depth + 1);
            return skip(t, a, depth + 1);
        }
        if ("!".equals(head)) return skip(t, pos + 1, depth + 1);
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        return pos + 1;
    }

    private static Set<Integer> indexedLeaf(Store store, String model,
                                            String field, String op, Object expected) {
        if (field.contains(".")) return null;
        if ("=".equals(op) || "==".equals(op)) return lookup(store, model, field, expected);
        if ("=?".equals(op)) return Values.bool(expected)
                ? lookup(store, model, field, expected) : null;
        if ("in".equals(op)) {
            Collection<?> vals = expected instanceof Collection<?> c ? c : List.of(expected);
            Set<Integer> out = new HashSet<>();
            for (Object v : vals) {
                Set<Integer> hits = lookup(store, model, field, v);
                if (hits == null) return null;
                out.addAll(hits);
            }
            return out;
        }
        return null;
    }

    private static Set<Integer> lookup(Store store, String model, String field, Object expected) {
        if (expected != null && !(expected instanceof Number || expected instanceof Boolean
                || expected instanceof CharSequence)) return null;
        return store.indexLookup(model, field, Values.indexKey(expected));
    }

    private static Set<Integer> intersect(Set<Integer> a, Set<Integer> b) {
        if (a == null) return b;
        if (b == null) return a;
        Set<Integer> small = a.size() <= b.size() ? a : b;
        Set<Integer> large = small == a ? b : a;
        Set<Integer> out = new HashSet<>();
        for (int id : small) if (large.contains(id)) out.add(id);
        return out;
    }

    private record Res(boolean value, int next) {}
    private record Res2(Set<Integer> ids, int next) {}
}
