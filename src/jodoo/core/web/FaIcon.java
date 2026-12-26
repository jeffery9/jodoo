package jodoo.core.web;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Allowlisted Font Awesome icon resolver shared by SSR and Java-side markup.
 * Only bounded {@code fa-* } specs naming a bundled offline glyph are emitted;
 * everything else returns the caller's escaped fallback.
 */
public final class FaIcon {
    public static final Set<String> NAMES = Set.of(
            "user", "users", "check", "check-square", "times", "plus", "edit", "trash",
            "search", "cog", "star", "calendar", "database", "bell", "envelope", "folder",
            "tag", "home", "file", "list", "bar-chart", "th-large", "table", "lock");

    private static final Pattern SPEC = Pattern.compile(
            "^(?:fa|fas|far|fab|fa-solid|fa-regular|fa-brands)\\s+(fa-[a-z0-9-]{1,40})$"
                    + "|^(fa-[a-z0-9-]{1,40})$");

    private FaIcon() {}

    public static String html(Object raw) {
        return html(raw, "");
    }

    public static String html(Object raw, String fallback) {
        if (raw == null) return fallback;
        String spec = String.valueOf(raw).trim();
        if (spec.length() > 64) return fallback;
        Matcher match = SPEC.matcher(spec.toLowerCase(Locale.ROOT));
        if (!match.matches()) return fallback;
        String name = match.group(1) != null
                ? match.group(1).substring(3) : match.group(2).substring(3);
        if (!NAMES.contains(name)) return fallback;
        return "<i class=\"fa fa-" + name + "\" aria-hidden=\"true\"></i>";
    }
}
