package jodoo.core.release;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * jodoo release identity, parsed from the checked-in {@code release.py} so that
 * the source tree, the Java runtime and CI share one authoritative version.
 */
public final class Release {
    private static final String RESOURCE = "release.py";
    private static final Pattern STRING = Pattern.compile("^\\s*([a-z_]+)\\s*=\\s*\"([^\"]*)\"\\s*$");
    private static final Pattern INTEGER = Pattern.compile("^\\s*([a-z_]+)\\s*=\\s*(\\d+)\\s*$");
    private static final Pattern TUPLE = Pattern.compile("^\\s*version_info\\s*=\\s*\\(([^)]*)\\)\\s*$");

    public static final String PRODUCT;
    public static final String EDITION;
    public static final String VERSION;
    public static final List<Object> VERSION_INFO;
    public static final String SERIE;
    public static final int MAJOR_VERSION;
    public static final String CODENAME;

    static {
        String source = readSource();
        String product = null;
        String edition = null;
        String version = null;
        String serie = null;
        String codename = null;
        Integer major = null;
        List<Object> tuple = null;
        for (String line : source.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            Matcher tupleMatch = TUPLE.matcher(trimmed);
            if (tupleMatch.matches()) {
                tuple = parseTuple(tupleMatch.group(1));
                continue;
            }
            Matcher stringMatch = STRING.matcher(trimmed);
            if (stringMatch.matches()) {
                switch (stringMatch.group(1)) {
                    case "product" -> product = stringMatch.group(2);
                    case "edition" -> edition = stringMatch.group(2);
                    case "version" -> version = stringMatch.group(2);
                    case "serie" -> serie = stringMatch.group(2);
                    case "codename" -> codename = stringMatch.group(2);
                    default -> { }
                }
                continue;
            }
            Matcher intMatch = INTEGER.matcher(trimmed);
            if (intMatch.matches() && "major_version".equals(intMatch.group(1)))
                major = Integer.valueOf(intMatch.group(2));
        }
        if (product == null || edition == null || version == null || serie == null
                || codename == null || major == null || tuple == null || tuple.size() < 3)
            throw new IllegalStateException("release.py is missing required release identity fields");
        String expected = major + "." + tuple.get(1) + "." + tuple.get(2);
        if (!version.equals(expected) || !serie.equals(major + "." + tuple.get(1)))
            throw new IllegalStateException("release.py version/serie disagree with version_info: " + version);
        PRODUCT = product;
        EDITION = edition;
        VERSION = version;
        VERSION_INFO = List.copyOf(tuple);
        SERIE = serie;
        MAJOR_VERSION = major;
        CODENAME = codename;
    }

    private Release() {}

    private static String readSource() {
        try (InputStream in = Release.class.getResourceAsStream("/" + RESOURCE)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Fall through to the working-tree copy.
        }
        try {
            return Files.readString(Path.of(RESOURCE), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("release.py is required on the classpath or in the working tree", e);
        }
    }

    private static List<Object> parseTuple(String body) {
        List<Object> items = new ArrayList<>();
        for (String raw : body.split(",")) {
            String token = raw.trim();
            if (token.isEmpty()) continue;
            if (token.length() >= 2 && token.startsWith("\"") && token.endsWith("\""))
                items.add(token.substring(1, token.length() - 1));
            else if (token.matches("\\d+"))
                items.add(Integer.valueOf(token));
            else
                throw new IllegalStateException("invalid version_info token: " + token);
        }
        return items;
    }

    /** Human-readable release label used by the client About dialog and logs. */
    public static String label() {
        return PRODUCT + " " + VERSION + " (" + EDITION + ")";
    }
}
