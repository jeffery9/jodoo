package jodoo.core.geo;

import jodoo.core.meta.FieldDef;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * R36 immutable geometry value with explicit SRID and bounded coordinates.
 * Canonical storage form in a GEOMETRY field is WKT; the sidecar
 * {@code <field>__bbox} holds the bounding box for candidate narrowing.
 */
public final class GeoGeometry {
    public enum Type {
        POINT, LINESTRING, POLYGON, MULTIPOINT, MULTILINESTRING, MULTIPOLYGON, GEOMETRY;

        public static Type parse(String s) {
            if (s == null || s.isBlank()) return GEOMETRY;
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        }
    }

    public record Coordinate(double x, double y) {
        public Coordinate {
            if (!Double.isFinite(x) || !Double.isFinite(y))
                throw new IllegalArgumentException("non-finite coordinate");
        }
    }

    public record Bbox(double minX, double minY, double maxX, double maxY) {
        public Bbox {
            if (!Double.isFinite(minX) || !Double.isFinite(minY)
                    || !Double.isFinite(maxX) || !Double.isFinite(maxY)
                    || minX > maxX || minY > maxY)
                throw new IllegalArgumentException("invalid bounding box");
        }

        public boolean intersects(Bbox o) {
            return o != null && minX <= o.maxX && maxX >= o.minX
                    && minY <= o.maxY && maxY >= o.minY;
        }

        public Bbox union(Bbox o) {
            if (o == null) return this;
            return new Bbox(Math.min(minX, o.minX), Math.min(minY, o.minY),
                    Math.max(maxX, o.maxX), Math.max(maxY, o.maxY));
        }

        public List<Double> toList() { return List.of(minX, minY, maxX, maxY); }

        public static Bbox from(Object v) {
            if (v instanceof Bbox b) return b;
            if (v instanceof List<?> l && l.size() == 4) {
                double[] d = new double[4];
                for (int i = 0; i < 4; i++) {
                    if (!(l.get(i) instanceof Number n))
                        throw new IllegalArgumentException("invalid bounding box coordinate");
                    d[i] = n.doubleValue();
                }
                return new Bbox(d[0], d[1], d[2], d[3]);
            }
            throw new IllegalArgumentException("invalid bounding box: " + v);
        }
    }

    public static final int DEFAULT_SRID = 4326;
    public static final int MAX_TEXT = 128 * 1024;
    public static final int MAX_COORDS = 4096;
    public static final int MAX_PARTS = 64;
    public static final double MAX_PROJECTED = 1e12;

    private final Type type;
    private final int srid;
    private final List<Coordinate> points;
    private final List<List<Coordinate>> lines;
    private final List<List<List<Coordinate>>> polygons;
    private final Bbox bbox;
    private final String wkt;
    private final int hash;

    private GeoGeometry(Type type, int srid, List<Coordinate> points,
                        List<List<Coordinate>> lines, List<List<List<Coordinate>>> polygons) {
        if (type == null || type == Type.GEOMETRY)
            throw new IllegalArgumentException("concrete geometry type required");
        if (srid < 0 || srid > 999999)
            throw new IllegalArgumentException("invalid srid: " + srid);
        this.type = type;
        this.srid = srid;
        this.points = List.copyOf(points);
        this.lines = List.copyOf(lines);
        List<List<List<Coordinate>>> copied = new ArrayList<>(polygons.size());
        for (List<List<Coordinate>> poly : polygons) copied.add(List.copyOf(poly));
        this.polygons = List.copyOf(copied);
        validate();
        this.bbox = computeBbox();
        this.wkt = WktGeoJson.toWkt(this);
        this.hash = Objects.hash(type, srid, this.points, this.lines, this.polygons);
    }

    public static GeoGeometry of(Type type, int srid, List<Coordinate> points,
                                 List<List<Coordinate>> lines,
                                 List<List<List<Coordinate>>> polygons) {
        return new GeoGeometry(type, srid, points, lines, polygons);
    }

    public static GeoGeometry point(int srid, double x, double y) {
        return new GeoGeometry(Type.POINT, srid, List.of(new Coordinate(x, y)), List.of(), List.of());
    }

    public static GeoGeometry point(double x, double y) {
        return point(DEFAULT_SRID, x, y);
    }

    /** Parses WKT, GeoJSON text, GeoJSON map or an existing geometry, validating field constraints. */
    public static GeoGeometry parse(Object v, FieldDef field) {
        int srid = field != null && field.srid > 0 ? field.srid : DEFAULT_SRID;
        Type constraint = field != null && field.geometryType != null
                ? Type.parse(field.geometryType) : Type.GEOMETRY;
        GeoGeometry g = parse(v, srid);
        if (constraint != Type.GEOMETRY && g.type != constraint)
            throw new IllegalArgumentException("geometry type " + g.type + " does not match "
                    + constraint + " for " + (field == null ? "field" : field.name));
        return g;
    }

    /** Parses WKT (optionally prefixed with {@code SRID=n;}), GeoJSON text or GeoJSON map. */
    public static GeoGeometry parse(Object v, int srid) {
        if (v instanceof GeoGeometry g) {
            if (g.srid != srid)
                throw new IllegalArgumentException("SRID mismatch: " + g.srid + " != " + srid);
            return g;
        }
        if (v instanceof CharSequence s) {
            String text = s.toString().trim();
            if (text.length() > MAX_TEXT)
                throw new IllegalArgumentException("geometry text too long");
            if (text.isEmpty()) throw new IllegalArgumentException("empty geometry");
            GeoGeometry g = text.startsWith("{") ? WktGeoJson.fromGeoJson(text)
                    : WktGeoJson.fromWkt(text);
            if (g.srid != srid)
                throw new IllegalArgumentException("SRID mismatch: " + g.srid + " != " + srid);
            return g;
        }
        if (v instanceof Map<?, ?> m) {
            GeoGeometry g = WktGeoJson.fromGeoJson(m);
            if (g.srid != srid)
                throw new IllegalArgumentException("SRID mismatch: " + g.srid + " != " + srid);
            return g;
        }
        throw new IllegalArgumentException("unsupported geometry value: "
                + (v == null ? "null" : v.getClass().getSimpleName()));
    }

    public static GeoGeometry parse(Object v) { return parse(v, DEFAULT_SRID); }

    public Type type() { return type; }
    public int srid() { return srid; }
    public Bbox bbox() { return bbox; }
    public String toWkt() { return wkt; }
    public String toWkt(boolean withSrid) {
        return withSrid ? "SRID=" + srid + ";" + wkt : wkt;
    }
    public Map<String, Object> toGeoJson() { return WktGeoJson.toGeoJson(this); }
    public List<Coordinate> points() { return points; }
    public List<List<Coordinate>> lines() { return lines; }
    public List<List<List<Coordinate>>> polygons() { return polygons; }

    /** All coordinates in a flat list, capped by {@link #MAX_COORDS}. */
    public List<Coordinate> flatten() {
        List<Coordinate> out = new ArrayList<>();
        out.addAll(points);
        for (List<Coordinate> line : lines) out.addAll(line);
        for (List<List<Coordinate>> poly : polygons)
            for (List<Coordinate> ring : poly) out.addAll(ring);
        return List.copyOf(out);
    }

    private void validate() {
        if (points.size() + lines.size() + polygons.size() > MAX_PARTS
                || flatten().size() > MAX_COORDS)
            throw new IllegalArgumentException("geometry coordinate count exceeds limit");
        switch (type) {
            case POINT -> {
                if (points.size() != 1 || !lines.isEmpty() || !polygons.isEmpty())
                    throw new IllegalArgumentException("POINT requires exactly one coordinate");
            }
            case MULTIPOINT -> {
                if (points.isEmpty() || points.size() > MAX_COORDS
                        || !lines.isEmpty() || !polygons.isEmpty())
                    throw new IllegalArgumentException("MULTIPOINT requires coordinates");
            }
            case LINESTRING -> {
                if (lines.size() != 1 || lines.get(0).size() < 2
                        || !points.isEmpty() || !polygons.isEmpty())
                    throw new IllegalArgumentException("LINESTRING requires at least two coordinates");
            }
            case MULTILINESTRING -> {
                if (lines.isEmpty() || !points.isEmpty() || !polygons.isEmpty())
                    throw new IllegalArgumentException("MULTILINESTRING requires lines");
                for (List<Coordinate> line : lines)
                    if (line.size() < 2)
                        throw new IllegalArgumentException("LINESTRING requires at least two coordinates");
            }
            case POLYGON -> {
                if (polygons.size() != 1 || !points.isEmpty() || !lines.isEmpty())
                    throw new IllegalArgumentException("POLYGON requires one polygon");
                checkPolygon(polygons.get(0));
            }
            case MULTIPOLYGON -> {
                if (polygons.isEmpty() || !points.isEmpty() || !lines.isEmpty())
                    throw new IllegalArgumentException("MULTIPOLYGON requires polygons");
                for (List<List<Coordinate>> poly : polygons) checkPolygon(poly);
            }
            default -> throw new IllegalArgumentException("concrete geometry type required");
        }
        for (Coordinate c : flatten()) checkCoordinate(c);
    }

    private void checkPolygon(List<List<Coordinate>> poly) {
        if (poly.isEmpty() || poly.size() > MAX_PARTS)
            throw new IllegalArgumentException("POLYGON requires at least one ring");
        for (List<Coordinate> ring : poly) {
            if (ring.size() < 4 || !ring.get(0).equals(ring.get(ring.size() - 1)))
                throw new IllegalArgumentException("POLYGON ring must be closed");
        }
    }

    private void checkCoordinate(Coordinate c) {
        if (!Double.isFinite(c.x()) || !Double.isFinite(c.y()))
            throw new IllegalArgumentException("non-finite coordinate");
        if (srid == DEFAULT_SRID) {
            if (c.x() < -180 || c.x() > 180 || c.y() < -90 || c.y() > 90)
                throw new IllegalArgumentException("coordinate out of WGS84 range");
        } else if (Math.abs(c.x()) > MAX_PROJECTED || Math.abs(c.y()) > MAX_PROJECTED) {
            throw new IllegalArgumentException("coordinate out of range");
        }
    }

    private Bbox computeBbox() {
        List<Coordinate> all = flatten();
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (Coordinate c : all) {
            minX = Math.min(minX, c.x());
            minY = Math.min(minY, c.y());
            maxX = Math.max(maxX, c.x());
            maxY = Math.max(maxY, c.y());
        }
        return new Bbox(minX, minY, maxX, maxY);
    }

    @Override public boolean equals(Object o) {
        return o instanceof GeoGeometry g && type == g.type && srid == g.srid
                && points.equals(g.points) && lines.equals(g.lines) && polygons.equals(g.polygons);
    }

    @Override public int hashCode() { return hash; }
    @Override public String toString() { return wkt; }
}
