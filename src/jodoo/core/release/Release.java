package jodoo.core.release;

import java.util.List;

/**
 * jodoo release identity, defined as Java constants (the pure-JDK equivalent of
 * Odoo's release.py). The web client, version API and release tooling all read
 * this class so the version has one authoritative source.
 */
public final class Release {
    public static final String PRODUCT = "jodoo";
    public static final String EDITION = "community";
    public static final int MAJOR_VERSION = 0;
    public static final int MINOR_VERSION = 0;
    public static final int PATCH_VERSION = 1;
    public static final String RELEASE_LEVEL = "final";
    public static final int SERIAL = 0;
    public static final String CODENAME = "";

    public static final String VERSION = MAJOR_VERSION + "." + MINOR_VERSION + "." + PATCH_VERSION;
    public static final String SERIE = MAJOR_VERSION + "." + MINOR_VERSION;
    public static final List<Object> VERSION_INFO = List.of(
            MAJOR_VERSION, MINOR_VERSION, PATCH_VERSION, RELEASE_LEVEL, SERIAL);

    private Release() {}

    /** Git tag corresponding to this release. */
    public static String tag() {
        return "v" + VERSION;
    }

    /** Human-readable release label used by the client About dialog and logs. */
    public static String label() {
        return PRODUCT + " " + VERSION + " (" + EDITION + ")";
    }
}
