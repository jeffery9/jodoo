package jodoo.core.geo;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.util.Map;

/**
 * R36 map view arch validation and controlled tile-source allowlist.
 * No external tile URL is used by default; arch attributes may only select a
 * named source from the allowlist, never an arbitrary URL.
 */
public final class MapView {
    public static final String VIEW_TYPE = "map";
    public static final String DEFAULT_TILE_SOURCE = "none";

    /** Named tile sources; URLs are fixed here and never taken from view arch. */
    public static final Map<String, String> TILE_SOURCES = Map.of(
            "none", "",
            "osm", "https://tile.openstreetmap.org/{z}/{x}/{y}.png");

    private MapView() {}

    public static String tileUrl(String source) {
        String key = source == null || source.isBlank() ? DEFAULT_TILE_SOURCE : source.trim();
        return TILE_SOURCES.getOrDefault(key, null);
    }

    /** Validates map arch attributes, rejecting external URLs and invalid coordinates. */
    public static void validateArch(Document doc) {
        Element root = doc.getDocumentElement();
        String tile = root.getAttribute("tile_source");
        if (!tile.isBlank() && !TILE_SOURCES.containsKey(tile.trim()))
            throw new IllegalArgumentException("unknown tile_source: " + tile);
        for (String attr : new String[]{"geo_field", "lat", "lng", "name_field"}) {
            String v = root.getAttribute(attr);
            if (!v.isBlank() && !v.matches("[a-z][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid map view field attribute " + attr + ": " + v);
        }
        String lat = root.getAttribute("default_lat");
        String lng = root.getAttribute("default_lng");
        if (!lat.isBlank()) checkCoord("default_lat", lat, -90, 90);
        if (!lng.isBlank()) checkCoord("default_lng", lng, -180, 180);
        String zoom = root.getAttribute("default_zoom");
        if (!zoom.isBlank()) {
            try {
                int z = Integer.parseInt(zoom.trim());
                if (z < 0 || z > 18) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("invalid default_zoom: " + zoom);
            }
        }
    }

    private static void checkCoord(String name, String raw, double min, double max) {
        try {
            double d = Double.parseDouble(raw.trim());
            if (!Double.isFinite(d) || d < min || d > max) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid " + name + ": " + raw);
        }
    }
}
