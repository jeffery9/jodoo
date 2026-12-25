package jodoo.core.geo;

import jodoo.core.geo.GeoGeometry.Coordinate;
import jodoo.core.geo.GeoGeometry.Type;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pure-JDK, hostile-input-bounded WKT and GeoJSON codec for {@link GeoGeometry}. */
public final class WktGeoJson {
    private static final int MAX_DEPTH = 8;
    private static final int MAX_TOKENS = 16384;

    private WktGeoJson() {}

    public static GeoGeometry fromWkt(String text) {
        if (text == null) throw new IllegalArgumentException("WKT is required");
        String s = text.trim();
        if (s.length() > GeoGeometry.MAX_TEXT)
            throw new IllegalArgumentException("geometry text too long");
        int srid = GeoGeometry.DEFAULT_SRID;
        if (s.regionMatches(true, 0, "SRID=", 0, 5)) {
            int semi = s.indexOf(';');
            if (semi < 0) throw new IllegalArgumentException("SRID prefix requires ';'");
            try { srid = Integer.parseInt(s.substring(5, semi).trim()); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("invalid SRID prefix"); }
            if (srid < 0 || srid > 999999)
                throw new IllegalArgumentException("invalid SRID prefix");
            s = s.substring(semi + 1).trim();
        }
        List<String> tokens = tokenize(s);
        Parser p = new Parser(tokens, srid);
        GeoGeometry g = p.geometry();
        if (p.pos != tokens.size()) throw new IllegalArgumentException("trailing WKT tokens");
        return g;
    }

    public static GeoGeometry fromGeoJson(String text) {
        if (text == null) throw new IllegalArgumentException("GeoJSON is required");
        if (text.length() > GeoGeometry.MAX_TEXT)
            throw new IllegalArgumentException("geometry text too long");
        Object parsed;
        try { parsed = Json.parse(text); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("invalid GeoJSON", e); }
        if (!(parsed instanceof Map<?, ?> m)) throw new IllegalArgumentException("GeoJSON object required");
        return fromGeoJson(m);
    }

    @SuppressWarnings("unchecked")
    public static GeoGeometry fromGeoJson(Map<?, ?> raw) {
        if (raw == null) throw new IllegalArgumentException("GeoJSON object required");
        Object typeObj = raw.get("type");
        if (!(typeObj instanceof CharSequence))
            throw new IllegalArgumentException("GeoJSON type is required");
        Type type;
        try { type = Type.parse(typeObj.toString()); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("unknown GeoJSON geometry type: " + typeObj); }
        if (type == Type.GEOMETRY) throw new IllegalArgumentException("unknown GeoJSON geometry type: " + typeObj);
        int srid = GeoGeometry.DEFAULT_SRID;
        if (raw.get("srid") != null) {
            if (!(raw.get("srid") instanceof Number n))
                throw new IllegalArgumentException("invalid GeoJSON srid");
            srid = n.intValue();
        }
        if (raw.get("crs") != null) {
            String crs = String.valueOf(raw.get("crs"));
            if (!crs.contains("4326") && !crs.contains("CRS84"))
                throw new IllegalArgumentException("unsupported GeoJSON CRS: " + crs);
        }
        Object coords = raw.get("coordinates");
        if (coords == null) throw new IllegalArgumentException("GeoJSON coordinates are required");
        List<Coordinate> points = List.of();
        List<List<Coordinate>> lines = List.of();
        List<List<List<Coordinate>>> polygons = List.of();
        switch (type) {
            case POINT -> points = List.of(readPoint(coords));
            case MULTIPOINT -> {
                List<?> arr = array(coords, 1);
                List<Coordinate> out = new ArrayList<>();
                for (Object item : arr) out.add(readPoint(item));
                points = out;
            }
            case LINESTRING -> lines = List.of(readLine(coords, 1));
            case MULTILINESTRING -> {
                List<?> arr = array(coords, 2);
                List<List<Coordinate>> out = new ArrayList<>();
                for (Object item : arr) out.add(readLine(item, 2));
                lines = out;
            }
            case POLYGON -> polygons = List.of(readPolygon(coords, 2));
            case MULTIPOLYGON -> {
                List<?> arr = array(coords, 3);
                List<List<List<Coordinate>>> out = new ArrayList<>();
                for (Object item : arr) out.add(readPolygon(item, 3));
                polygons = out;
            }
            default -> throw new IllegalArgumentException("unknown GeoJSON geometry type: " + type);
        }
        return GeoGeometry.of(type, srid, points, lines, polygons);
    }

    public static String toWkt(GeoGeometry g) {
        StringBuilder sb = new StringBuilder();
        sb.append(g.type().name()).append(' ');
        switch (g.type()) {
            case POINT -> {
                sb.append('(');
                coord(sb, g.points().get(0));
                sb.append(')');
            }
            case MULTIPOINT -> partList(sb, g.points(), true);
            case LINESTRING -> coordList(sb, g.lines().get(0));
            case MULTILINESTRING -> {
                sb.append('(');
                for (int i = 0; i < g.lines().size(); i++) {
                    if (i > 0) sb.append(',');
                    coordList(sb, g.lines().get(i));
                }
                sb.append(')');
            }
            case POLYGON -> ringList(sb, g.polygons().get(0));
            case MULTIPOLYGON -> {
                sb.append('(');
                for (int i = 0; i < g.polygons().size(); i++) {
                    if (i > 0) sb.append(',');
                    ringList(sb, g.polygons().get(i));
                }
                sb.append(')');
            }
            default -> throw new IllegalArgumentException("cannot serialize " + g.type());
        }
        return sb.toString();
    }

    public static Map<String, Object> toGeoJson(GeoGeometry g) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", g.type().name());
        out.put("srid", g.srid());
        switch (g.type()) {
            case POINT -> out.put("coordinates", pair(g.points().get(0)));
            case MULTIPOINT -> out.put("coordinates", pairs(g.points()));
            case LINESTRING -> out.put("coordinates", pairs(g.lines().get(0)));
            case MULTILINESTRING -> {
                List<Object> lines = new ArrayList<>();
                for (List<Coordinate> line : g.lines()) lines.add(pairs(line));
                out.put("coordinates", lines);
            }
            case POLYGON -> out.put("coordinates", rings(g.polygons().get(0)));
            case MULTIPOLYGON -> {
                List<Object> polys = new ArrayList<>();
                for (List<List<Coordinate>> poly : g.polygons()) polys.add(rings(poly));
                out.put("coordinates", polys);
            }
            default -> throw new IllegalArgumentException("cannot serialize " + g.type());
        }
        return out;
    }

    private static List<Object> pair(Coordinate c) { return List.of(c.x(), c.y()); }
    private static List<Object> pairs(List<Coordinate> cs) {
        List<Object> out = new ArrayList<>(cs.size());
        for (Coordinate c : cs) out.add(pair(c));
        return out;
    }
    private static List<Object> rings(List<List<Coordinate>> poly) {
        List<Object> out = new ArrayList<>(poly.size());
        for (List<Coordinate> ring : poly) out.add(pairs(ring));
        return out;
    }

    private static void coord(StringBuilder sb, Coordinate c) {
        sb.append(num(c.x())).append(' ').append(num(c.y()));
    }

    private static void coordList(StringBuilder sb, List<Coordinate> cs) {
        sb.append('(');
        for (int i = 0; i < cs.size(); i++) {
            if (i > 0) sb.append(',');
            coord(sb, cs.get(i));
        }
        sb.append(')');
    }

    private static void ringList(StringBuilder sb, List<List<Coordinate>> poly) {
        sb.append('(');
        for (int i = 0; i < poly.size(); i++) {
            if (i > 0) sb.append(',');
            coordList(sb, poly.get(i));
        }
        sb.append(')');
    }

    private static void partList(StringBuilder sb, List<Coordinate> cs, boolean wrapEach) {
        sb.append('(');
        for (int i = 0; i < cs.size(); i++) {
            if (i > 0) sb.append(',');
            if (wrapEach) sb.append('(');
            coord(sb, cs.get(i));
            if (wrapEach) sb.append(')');
        }
        sb.append(')');
    }

    private static String num(double d) {
        if (d == 0.0) return "0";
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        return Double.toString(d);
    }

    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '(' || c == ')' || c == ',') {
                out.add(String.valueOf(c));
                i++;
            } else if (Character.isLetter(c)) {
                int start = i;
                while (i < s.length() && Character.isLetter(s.charAt(i))) i++;
                out.add(s.substring(start, i).toUpperCase(Locale.ROOT));
            } else if (c == '+' || c == '-' || c == '.' || Character.isDigit(c)) {
                int start = i;
                if (c == '+' || c == '-') i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
                if (i < s.length() && s.charAt(i) == '.') {
                    i++;
                    while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
                }
                if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                    i++;
                    if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                    int digits = i;
                    while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
                    if (i == digits) throw new IllegalArgumentException("invalid WKT number");
                }
                out.add(s.substring(start, i));
            } else {
                throw new IllegalArgumentException("unexpected WKT character: " + c);
            }
            if (out.size() > MAX_TOKENS) throw new IllegalArgumentException("WKT token limit exceeded");
        }
        return out;
    }

    private static final class Parser {
        private final List<String> tokens;
        private final int srid;
        private int pos;
        private int coords;

        Parser(List<String> tokens, int srid) { this.tokens = tokens; this.srid = srid; }

        GeoGeometry geometry() {
            if (pos >= tokens.size()) throw new IllegalArgumentException("unexpected end of WKT");
            String kw = tokens.get(pos++);
            List<Coordinate> points = List.of();
            List<List<Coordinate>> lines = List.of();
            List<List<List<Coordinate>>> polygons = List.of();
            switch (kw) {
                case "POINT" -> points = List.of(point());
                case "MULTIPOINT" -> {
                    expect("(");
                    List<Coordinate> out = new ArrayList<>();
                    if (peek("(")) {
                        while (true) {
                            expect("(");
                            out.add(pointBody());
                            expect(")");
                            if (!comma()) break;
                        }
                    } else {
                        while (true) {
                            out.add(pointBody());
                            if (!comma()) break;
                        }
                    }
                    expect(")");
                    points = out;
                }
                case "LINESTRING" -> lines = List.of(line());
                case "MULTILINESTRING" -> {
                    expect("(");
                    List<List<Coordinate>> out = new ArrayList<>();
                    while (true) {
                        out.add(line());
                        if (!comma()) break;
                    }
                    expect(")");
                    lines = out;
                }
                case "POLYGON" -> polygons = List.of(polygon());
                case "MULTIPOLYGON" -> {
                    expect("(");
                    List<List<List<Coordinate>>> out = new ArrayList<>();
                    while (true) {
                        out.add(polygon());
                        if (!comma()) break;
                    }
                    expect(")");
                    polygons = out;
                }
                default -> throw new IllegalArgumentException("unknown WKT geometry: " + kw);
            }
            return GeoGeometry.of(Type.valueOf(kw), srid, points, lines, polygons);
        }

        private Coordinate point() {
            expect("(");
            Coordinate c = pointBody();
            expect(")");
            return c;
        }

        private Coordinate pointBody() {
            if (++coords > GeoGeometry.MAX_COORDS)
                throw new IllegalArgumentException("geometry coordinate count exceeds limit");
            double x = number(), y = number();
            return new Coordinate(x, y);
        }

        private List<Coordinate> line() {
            expect("(");
            List<Coordinate> out = new ArrayList<>();
            while (true) {
                out.add(pointBody());
                if (!comma()) break;
            }
            expect(")");
            return out;
        }

        private List<List<Coordinate>> polygon() {
            expect("(");
            List<List<Coordinate>> out = new ArrayList<>();
            while (true) {
                out.add(line());
                if (!comma()) break;
            }
            expect(")");
            return out;
        }

        private double number() {
            if (pos >= tokens.size()) throw new IllegalArgumentException("unexpected end of WKT");
            try {
                double d = Double.parseDouble(tokens.get(pos++));
                if (!Double.isFinite(d)) throw new IllegalArgumentException("non-finite coordinate");
                return d;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("invalid WKT number: " + tokens.get(pos - 1));
            }
        }

        private boolean peek(String token) {
            return pos < tokens.size() && token.equals(tokens.get(pos));
        }

        private void expect(String token) {
            if (!peek(token)) throw new IllegalArgumentException("expected '" + token + "' in WKT");
            pos++;
        }

        private boolean comma() {
            if (peek(",")) { pos++; return true; }
            return false;
        }
    }

    private static Coordinate readPoint(Object raw) {
        List<?> arr = array(raw, 1);
        if (arr.size() < 2) throw new IllegalArgumentException("coordinate pair requires two numbers");
        return new Coordinate(num(arr.get(0)), num(arr.get(1)));
    }

    private static List<Coordinate> readLine(Object raw, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("GeoJSON nesting too deep");
        List<?> arr = array(raw, depth);
        List<Coordinate> out = new ArrayList<>(arr.size());
        for (Object item : arr) out.add(readPoint(item));
        return out;
    }

    private static List<List<Coordinate>> readPolygon(Object raw, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("GeoJSON nesting too deep");
        List<?> arr = array(raw, depth);
        List<List<Coordinate>> out = new ArrayList<>(arr.size());
        for (Object item : arr) out.add(readLine(item, depth + 1));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<?> array(Object raw, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("GeoJSON nesting too deep");
        if (!(raw instanceof List<?> l)) throw new IllegalArgumentException("GeoJSON array expected");
        return l;
    }

    private static double num(Object o) {
        if (!(o instanceof Number n))
            throw new IllegalArgumentException("non-numeric GeoJSON coordinate");
        double d = n.doubleValue();
        if (!Double.isFinite(d)) throw new IllegalArgumentException("non-finite coordinate");
        return d;
    }
}
