package jodoo.core.config;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.util.Enumeration;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Eager TLS credential resolution and PKCS#12 validation for {@link ServerConfig}.
 *
 * <p>Passwords may be supplied inline, via {@code file:<path>} (first UTF-8 line) or
 * {@code env:<VAR>} (uppercase allowlisted environment variable). When the configured
 * password is blank, {@code JODOO_TLS_KEYSTORE_PASSWORD} is used as a fallback.
 * Credentials are validated before the HTTP listener starts: the keystore must be
 * readable, PKCS#12 and contain at least one private key entry whose key password
 * matches. Diagnostics and {@link #describe()} never contain secret material.</p>
 */
public final class TlsCredentials {
    private static final Pattern ENV_VAR = Pattern.compile("^[A-Z_][A-Z0-9_]*$");
    private static final int MAX_PASSWORD_LENGTH = 1024;

    public enum PasswordSource { INLINE, FILE, ENV }

    private final String keystore;
    private final PasswordSource passwordSource;
    private final int keyEntries;
    private final SSLContext context;

    private TlsCredentials(String keystore, PasswordSource passwordSource,
                           int keyEntries, SSLContext context) {
        this.keystore = keystore;
        this.passwordSource = passwordSource;
        this.keyEntries = keyEntries;
        this.context = context;
    }

    /** Returns null when TLS is disabled; otherwise resolves and validates all credentials. */
    public static TlsCredentials load(ServerConfig config) {
        if (config == null) throw new IllegalArgumentException("config is required");
        if (!config.tlsEnabled()) return null;
        String path = config.tlsKeystore();
        if (path == null || path.isBlank())
            throw new IllegalArgumentException("tlsKeystore is required when tlsEnabled");
        Resolved password = resolvePassword(config.tlsKeystorePassword());
        if (password.value().isEmpty())
            throw new IllegalArgumentException("tlsKeystorePassword is required when tlsEnabled");
        char[] chars = password.value().toCharArray();
        try {
            Path file = Path.of(path);
            if (!Files.isRegularFile(file))
                throw new IllegalArgumentException("TLS keystore not found: " + path);
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(file)) {
                ks.load(in, chars);
            }
            int keys = 0;
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (!ks.isKeyEntry(alias)) continue;
                Key key = ks.getKey(alias, chars);
                if (!(key instanceof PrivateKey))
                    throw new IllegalArgumentException("TLS keystore has no private key entry: " + path);
                keys++;
            }
            if (keys == 0)
                throw new IllegalArgumentException("TLS keystore has no private key entry: " + path);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, chars);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, null);
            return new TlsCredentials(path, password.source(), keys, ctx);
        } catch (IOException e) {
            throw new IllegalArgumentException("invalid TLS keystore or credentials: " + path, e);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("invalid TLS keystore or credentials: " + path, e);
        } finally {
            java.util.Arrays.fill(chars, '\0');
        }
    }

    public SSLContext sslContext() { return context; }
    public String keystore() { return keystore; }
    public PasswordSource passwordSource() { return passwordSource; }
    public int keyEntries() { return keyEntries; }

    /** Secret-free diagnostic summary suitable for startup logs and --check. */
    public String describe() {
        return "keystore=" + keystore + ", passwordSource="
                + passwordSource.name().toLowerCase(Locale.ROOT) + ", keyEntries=" + keyEntries;
    }

    private record Resolved(String value, PasswordSource source) {}

    private static Resolved resolvePassword(String raw) {
        String value = raw == null || raw.isBlank()
                ? System.getenv("JODOO_TLS_KEYSTORE_PASSWORD") : raw.trim();
        if (value == null || value.isBlank()) return new Resolved("", PasswordSource.INLINE);
        if (value.startsWith("file:")) {
            String file = value.substring("file:".length()).trim();
            if (file.isEmpty()) throw new IllegalArgumentException("TLS password file path is required");
            try {
                String line = Files.readString(Path.of(file), StandardCharsets.UTF_8)
                        .split("\\R", 2)[0].trim();
                if (line.isEmpty() || line.length() > MAX_PASSWORD_LENGTH)
                    throw new IllegalArgumentException("invalid TLS password file: " + file);
                return new Resolved(line, PasswordSource.FILE);
            } catch (IOException e) {
                throw new IllegalArgumentException("cannot read TLS password file: " + file, e);
            }
        }
        if (value.startsWith("env:")) {
            String name = value.substring("env:".length()).trim();
            if (!ENV_VAR.matcher(name).matches())
                throw new IllegalArgumentException("invalid TLS password env var: " + name);
            String secret = System.getenv(name);
            if (secret == null || secret.isBlank())
                throw new IllegalArgumentException("TLS password env var is unset: " + name);
            return new Resolved(secret.trim(), PasswordSource.ENV);
        }
        if (value.length() > MAX_PASSWORD_LENGTH)
            throw new IllegalArgumentException("TLS password exceeds maximum length");
        return new Resolved(value, PasswordSource.INLINE);
    }
}
