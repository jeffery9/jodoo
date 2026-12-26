package jodoo.core.message;

import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * R31-style config secret resolution for R41 webhook endpoint declarations.
 * Only inline values and {@code env:<UPPER_SNAKE_VAR>} references are accepted;
 * the environment lookup is injectable so resolution is deterministic in tests.
 */
public final class WebhookSecretResolver {
    private static final Pattern ENV_VAR = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final int MAX_SECRET_LENGTH = 256;

    private final Function<String, String> envLookup;

    public WebhookSecretResolver() { this(System::getenv); }

    public WebhookSecretResolver(Function<String, String> envLookup) {
        if (envLookup == null) throw new IllegalArgumentException("env lookup is required");
        this.envLookup = envLookup;
    }

    /** Resolves a declared secret into the value used for signing; never returns the reference. */
    public String resolve(String declared) {
        if (declared == null || declared.isBlank())
            throw new IllegalArgumentException("webhook secret is required");
        String value = declared.trim();
        if (value.startsWith("env:")) {
            String name = value.substring("env:".length()).trim();
            if (!ENV_VAR.matcher(name).matches())
                throw new IllegalArgumentException("invalid webhook secret env var");
            String secret = envLookup.apply(name);
            if (secret == null || secret.isBlank() || secret.trim().length() > MAX_SECRET_LENGTH)
                throw new IllegalArgumentException("webhook secret env var is unset or too long");
            return secret.trim();
        }
        if (value.startsWith("file:"))
            throw new IllegalArgumentException("webhook secret file sources are not supported");
        if (value.length() > MAX_SECRET_LENGTH)
            throw new IllegalArgumentException("webhook secret is too long");
        return value;
    }
}
