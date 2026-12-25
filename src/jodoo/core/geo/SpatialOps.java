package jodoo.core.geo;

import jodoo.core.geo.GeoGeometry.Bbox;
import jodoo.core.geo.GeoGeometry.Coordinate;
import jodoo.core.geo.GeoGeometry.Type;

import java.util.ArrayList;
import java.util.List;

/**
 * R36 spatial predicate SPI. Exact geometry evaluation always runs in Java;
 * candidate bounds may narrow {@code Store}/JDBC queries beforehand.
 * SRID mismatch is rejected rather than silently comparing incompatible axes.
 */
public interface SpatialOps {
    SpatialOps DEFAULT = new Default();

    /** Distance in metres for EPSG:4326, or in coordinate units for projected SRIDs. */
    double distance(GeoGeometry a, GeoGeometry b);

    boolean within(GeoGeometry a, GeoGeometry b);

    boolean contains(GeoGeometry a, GeoGeometry b);

    boolean intersects(GeoGeometry a, GeoGeometry b);

    Bbox bbox(GeoGeometry g);

    /** Area in square metres for EPSG:4326 (equirectangular approximation), else units^2. */
    double area(GeoGeometry g);

    /** Length in metres for EPSG:4326, else coordinate units. */
    double length(GeoGeometry g);

    /** Parses one spatial-domain operand: a geometry or {@code [geometry, distance]}. */
    static Operand operand(Object raw, int srid) {
        GeoGeometry geometry;
        Double distance = null;
        if (raw instanceof List<?> l && l.size() == 2 && l.get(1) instanceof Number n) {
            geometry = GeoGeometry.parse(l.get(0), srid);
            distance = n.doubleValue();
            if (!Double.isFinite(distance) || distance < 0 || distance > 20_000_000.0)
                throw new IllegalArgumentException("invalid spatial distance: " + distance);
        } else {
            geometry = GeoGeometry.parse(raw, srid);
        }
        return new Operand(geometry, distance);
    }

    record Operand(GeoGeometry geometry, Double distance) {}

    /** Shared check used by all implementations. */
    static void checkSameSrid(GeoGeometry a, GeoGeometry b) {
        if (a == null || b == null) throw new IllegalArgumentException("geometry is required");
        if (a.srid() != b.srid())
            throw new IllegalArgumentException("SRID mismatch: " + a.srid() + " != " + b.srid());
    }

    /** Pure-JDK default implementation over bounded coordinate lists. */
    final class Default implements SpatialOps {
        private static final double EARTH_RADIUS = 6_371_008.8;
        private static final double DEG_TO_METRE = 111_320.0;

        @Override public Bbox bbox(GeoGeometry g) {
            return g.bbox();
        }

        @Override public double distance(GeoGeometry a, GeoGeometry b) {
            checkSameSrid(a, b);
            List<Coordinate> pa = a.flatten(), pb = b.flatten();
            double best = Double.POSITIVE_INFINITY;
            for (Coordinate ca : pa)
                for (Coordinate cb : pb)
                    best = Math.min(best, distancePoint(ca, cb, a.srid()));
            for (Segment s : segments(a))
                for (Coordinate c : pb)
                    best = Math.min(best, distancePointSegment(c, s, a.srid()));
            for (Segment s : segments(b))
                for (Coordinate c : pa)
                    best = Math.min(best, distancePointSegment(c, s, a.srid()));
            for (Segment sa : segments(a))
                for (Segment sb : segments(b))
                    if (segmentsIntersect(sa, sb, a.srid())) return 0;
            return best;
        }

        @Override public boolean intersects(GeoGeometry a, GeoGeometry b) {
            checkSameSrid(a, b);
            if (!a.bbox().intersects(b.bbox())) return false;
            if (a.type() == Type.POINT && b.type() == Type.POINT)
                return a.points().get(0).equals(b.points().get(0));
            if (a.type() == Type.POINT) return pointIntersectsGeometry(a.points().get(0), b, a.srid());
            if (b.type() == Type.POINT) return pointIntersectsGeometry(b.points().get(0), a, a.srid());
            List<Segment> sa = segments(a), sb = segments(b);
            for (Segment x : sa)
                for (Segment y : sb)
                    if (segmentsIntersect(x, y, a.srid())) return true;
            if (hasPolygon(a) && containsAnyVertex(a, b.flatten(), a.srid())) return true;
            if (hasPolygon(b) && containsAnyVertex(b, a.flatten(), a.srid())) return true;
            return false;
        }

        @Override public boolean within(GeoGeometry a, GeoGeometry b) {
            checkSameSrid(a, b);
            Bbox ba = a.bbox(), bb = b.bbox();
            if (ba.minX() < bb.minX() || ba.minY() < bb.minY()
                    || ba.maxX() > bb.maxX() || ba.maxY() > bb.maxY()) return false;
            if (b.type() == Type.POINT)
                return a.type() == Type.POINT && a.points().get(0).equals(b.points().get(0));
            if (b.type() == Type.LINESTRING)
                return !hasPolygon(a) && allOnLine(a.flatten(), segments(b), a.srid());
            if (hasPolygon(b)) {
                List<List<List<Coordinate>>> polys = b.polygons();
                for (Coordinate c : a.flatten())
                    if (!insideAnyPolygon(c, polys, a.srid())) return false;
                if (hasPolygon(a))
                    for (Segment s : segments(a))
                        for (List<List<Coordinate>> poly : polys)
                            if (crossesBoundary(s, poly, a.srid())) return false;
                return true;
            }
            return intersects(a, b);
        }

        @Override public boolean contains(GeoGeometry a, GeoGeometry b) {
            return within(b, a);
        }

        @Override public double area(GeoGeometry g) {
            double planar = 0;
            for (List<List<Coordinate>> poly : g.polygons()) {
                double sum = 0;
                for (int i = 0; i < poly.size(); i++) {
                    double ring = ringArea(poly.get(i));
                    sum += i == 0 ? ring : -ring;
                }
                planar += Math.max(0, sum);
            }
            if (g.srid() != GeoGeometry.DEFAULT_SRID || g.polygons().isEmpty()) return planar;
            double avgLat = g.bbox().minY() + (g.bbox().maxY() - g.bbox().minY()) / 2;
            double latScale = DEG_TO_METRE * DEG_TO_METRE * Math.max(0.01, Math.cos(Math.toRadians(avgLat)));
            return planar * latScale;
        }

        @Override public double length(GeoGeometry g) {
            double total = 0;
            for (Segment s : segments(g)) total += distancePoint(s.a, s.b, g.srid());
            return total;
        }

        private static double ringArea(List<Coordinate> ring) {
            double sum = 0;
            for (int i = 0; i + 1 < ring.size(); i++) {
                Coordinate a = ring.get(i), b = ring.get(i + 1);
                sum += a.x() * b.y() - b.x() * a.y();
            }
            return Math.abs(sum) / 2;
        }

        private static boolean hasPolygon(GeoGeometry g) {
            return g.type() == Type.POLYGON || g.type() == Type.MULTIPOLYGON;
        }

        private static List<Segment> segments(GeoGeometry g) {
            List<Segment> out = new ArrayList<>();
            for (List<Coordinate> line : g.lines()) addSegments(out, line);
            for (List<List<Coordinate>> poly : g.polygons())
                for (List<Coordinate> ring : poly) addSegments(out, ring);
            return out;
        }

        private static void addSegments(List<Segment> out, List<Coordinate> cs) {
            for (int i = 0; i + 1 < cs.size(); i++) out.add(new Segment(cs.get(i), cs.get(i + 1)));
        }

        private static boolean pointIntersectsGeometry(Coordinate p, GeoGeometry g, int srid) {
            if (hasPolygon(g)) return insideAnyPolygon(p, g.polygons(), srid);
            for (Segment s : segments(g))
                if (distancePointSegment(p, s, srid) <= 1e-9) return true;
            return false;
        }

        private static boolean containsAnyVertex(GeoGeometry container, List<Coordinate> points, int srid) {
            for (Coordinate c : points)
                if (insideAnyPolygon(c, container.polygons(), srid)) return true;
            return false;
        }

        private static boolean allOnLine(List<Coordinate> points, List<Segment> segments, int srid) {
            for (Coordinate c : points) {
                boolean on = false;
                for (Segment s : segments)
                    if (distancePointSegment(c, s, srid) <= 1e-9) { on = true; break; }
                if (!on) return false;
            }
            return true;
        }

        private static boolean insideAnyPolygon(Coordinate p, List<List<List<Coordinate>>> polys, int srid) {
            for (List<List<Coordinate>> poly : polys) {
                if (!onSegmentOrBoundary(p, poly.get(0), srid)) continue;
                boolean inHole = false;
                for (int i = 1; i < poly.size(); i++)
                    if (pointInRing(p, poly.get(i))) { inHole = true; break; }
                if (!inHole) return true;
            }
            return false;
        }

        private static boolean onSegmentOrBoundary(Coordinate p, List<Coordinate> ring, int srid) {
            for (int i = 0; i + 1 < ring.size(); i++)
                if (distancePointSegment(p, new Segment(ring.get(i), ring.get(i + 1)), srid) <= 1e-9)
                    return true;
            return pointInRing(p, ring);
        }

        private static boolean crossesBoundary(Segment s, List<List<Coordinate>> poly, int srid) {
            for (List<Coordinate> ring : poly)
                for (int i = 0; i + 1 < ring.size(); i++)
                    if (segmentsIntersect(s, new Segment(ring.get(i), ring.get(i + 1)), srid))
                        return true;
            return false;
        }

        /** Ray casting on the ring; boundary handled by {@link #onSegmentOrBoundary}. */
        private static boolean pointInRing(Coordinate p, List<Coordinate> ring) {
            boolean inside = false;
            for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
                Coordinate a = ring.get(i), b = ring.get(j);
                if ((a.y() > p.y()) != (b.y() > p.y())
                        && p.x() < (b.x() - a.x()) * (p.y() - a.y()) / (b.y() - a.y()) + a.x())
                    inside = !inside;
            }
            return inside;
        }

        private static boolean segmentsIntersect(Segment a, Segment b, int srid) {
            if (distancePointSegment(a.a, b, srid) <= 1e-9
                    || distancePointSegment(a.b, b, srid) <= 1e-9
                    || distancePointSegment(b.a, a, srid) <= 1e-9
                    || distancePointSegment(b.b, a, srid) <= 1e-9) return true;
            double o1 = cross(a.a, a.b, b.a), o2 = cross(a.a, a.b, b.b);
            double o3 = cross(b.a, b.b, a.a), o4 = cross(b.a, b.b, a.b);
            return o1 * o2 < 0 && o3 * o4 < 0;
        }

        private static double cross(Coordinate a, Coordinate b, Coordinate c) {
            return (b.x() - a.x()) * (c.y() - a.y()) - (b.y() - a.y()) * (c.x() - a.x());
        }

        private record Segment(Coordinate a, Coordinate b) {}

        private static double distancePointSegment(Coordinate p, Segment s, int srid) {
            double dx = s.b.x() - s.a.x(), dy = s.b.y() - s.a.y();
            double len2 = dx * dx + dy * dy;
            if (len2 == 0) return distancePoint(p, s.a, srid);
            double t = ((p.x() - s.a.x()) * dx + (p.y() - s.a.y()) * dy) / len2;
            t = Math.max(0, Math.min(1, t));
            return distancePoint(p, new Coordinate(s.a.x() + t * dx, s.a.y() + t * dy), srid);
        }

        private static double distancePoint(Coordinate a, Coordinate b, int srid) {
            if (srid == GeoGeometry.DEFAULT_SRID) return haversine(a, b);
            double dx = a.x() - b.x(), dy = a.y() - b.y();
            return Math.sqrt(dx * dx + dy * dy);
        }

        private static double haversine(Coordinate a, Coordinate b) {
            double lat1 = Math.toRadians(a.y()), lat2 = Math.toRadians(b.y());
            double dLat = lat2 - lat1, dLon = Math.toRadians(b.x() - a.x());
            double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                    + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
            return 2 * EARTH_RADIUS * Math.asin(Math.min(1, Math.sqrt(h)));
        }
    }
}
