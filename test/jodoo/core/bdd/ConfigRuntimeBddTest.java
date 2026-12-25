package jodoo.core.bdd;

import jodoo.core.config.JodooConfig;
import jodoo.core.config.ServerConfig;
import jodoo.core.config.TlsCredentials;
import jodoo.core.http.JodooServer;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.store.MemoryStore;
import jodoo.core.test.Test;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.List;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/config_runtime.feature. */
public class ConfigRuntimeBddTest {

    private static Path tempDir() throws Exception {
        Path dir = Files.createTempDirectory("jodoo-config-runtime-");
        dir.toFile().deleteOnExit();
        return dir;
    }

    private static Path tempFile(String name, String content) throws Exception {
        Path file = tempDir().resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        file.toFile().deleteOnExit();
        return file;
    }

    @Test("Given a YAML config file watched by JodooConfig reloadable; when I change server.maxBodyBytes and reload; then the new snapshot is published and an unchanged reload is a no-op; when the file contains an unknown key or a structural port change; then the previous valid snapshot is preserved")
    public void reloadablePublishesValidSnapshotsOnly() throws Exception {
        Path file = tempFile("jodoo.yaml", """
                server:
                  port: 8211
                  maxBodyBytes: 4096
                """);
        JodooConfig.Reloadable holder = JodooConfig.reloadable(file);
        eq(holder.current().server().port(), 8211);
        eq(holder.current().server().maxBodyBytes(), 4096);

        eq(holder.reloadIfChanged().status(), JodooConfig.Reloadable.Status.UNCHANGED);
        Files.writeString(file, """
                server:
                  port: 8211
                  maxBodyBytes: 8192
                """, StandardCharsets.UTF_8);
        JodooConfig.Reloadable.Result changed = holder.reloadIfChanged();
        eq(changed.status(), JodooConfig.Reloadable.Status.RELOADED);
        eq(holder.current().server().maxBodyBytes(), 8192);
        eq(holder.reloadIfChanged().status(), JodooConfig.Reloadable.Status.UNCHANGED);

        Files.writeString(file, "server:\n  port: 8211\n  unknownKey: 1\n", StandardCharsets.UTF_8);
        JodooConfig.Reloadable.Result invalid = holder.reloadIfChanged();
        eq(invalid.status(), JodooConfig.Reloadable.Status.FAILED);
        eq(holder.current().server().maxBodyBytes(), 8192);

        Files.writeString(file, """
                server:
                  port: 8212
                  maxBodyBytes: 16384
                """, StandardCharsets.UTF_8);
        JodooConfig.Reloadable.Result structural = holder.withValidator((candidate, previous) -> false)
                .reloadIfChanged();
        eq(structural.status(), JodooConfig.Reloadable.Status.REJECTED);
        eq(holder.current().server().port(), 8211);
        eq(holder.current().server().maxBodyBytes(), 8192);
    }

    @Test("Given a JodooServer attached to a reloadable config; when I change server.maxBodyBytes in the file; then reloadConfigIfChanged publishes the new limit; when I change server.port in the file; then the server keeps its prior configuration")
    public void serverAppliesLiveReloadAndRejectsStructuralChanges() throws Exception {
        Path file = tempFile("live.yaml", """
                server:
                  port: 0
                  maxBodyBytes: 4096
                """);
        JodooConfig.Reloadable holder = JodooConfig.reloadable(file);
        RpcServer rpc = new RpcServer(RegistryPresets.withResModels(List.of()), new MemoryStore());
        JodooServer server = new JodooServer(rpc, holder.current().server());
        server.withReloadable(holder);
        try {
            eq(server.config().maxBodyBytes(), 4096);
            Files.writeString(file, """
                    server:
                      port: 0
                      maxBodyBytes: 12288
                    """, StandardCharsets.UTF_8);
            eq(server.reloadConfigIfChanged().status(), JodooConfig.Reloadable.Status.RELOADED);
            eq(server.config().maxBodyBytes(), 12288);

            Files.writeString(file, """
                    server:
                      port: 8299
                      maxBodyBytes: 20480
                    """, StandardCharsets.UTF_8);
            eq(server.reloadConfigIfChanged().status(), JodooConfig.Reloadable.Status.REJECTED);
            eq(server.config().maxBodyBytes(), 12288);
            eq(holder.current().server().port(), 0);
        } finally {
            server.stop();
        }
    }

    private static Path keystore(String password) throws Exception {
        Path file = tempDir().resolve("tls.ks");
        file.toFile().deleteOnExit();
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        Certificate certificate = selfSignedCertificate(pair);
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, password.toCharArray());
        ks.setKeyEntry("jodoo-test", pair.getPrivate(), password.toCharArray(),
                new Certificate[] { certificate });
        try (OutputStream out = Files.newOutputStream(file)) {
            ks.store(out, password.toCharArray());
        }
        return file;
    }

    /** Minimal DER X.509 certificate carrying the generated public key (test fixture only). */
    private static Certificate selfSignedCertificate(KeyPair pair) throws Exception {
        byte[] sigAlg = seq(oid("1.2.840.113549.1.1.11"), der(0x05, new byte[0]));
        byte[] name = seq(set(seq(oid("2.5.4.3"), der(0x0C, "localhost".getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = seq(der(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)),
                der(0x17, "350101000000Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] tbs = seq(
                der(0xA0, integer(new byte[] { 2 })),
                integer(new byte[] { 1 }),
                sigAlg, name, validity, name,
                pair.getPublic().getEncoded());
        byte[] cert = seq(tbs, sigAlg, der(0x03, concat(new byte[256])));
        return CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(cert));
    }

    private static byte[] der(int tag, byte[]... parts) {
        byte[] body = concat(parts);
        byte[] length;
        if (body.length < 128) length = new byte[] { (byte) body.length };
        else {
            byte[] raw = java.math.BigInteger.valueOf(body.length).toByteArray();
            int skip = raw.length > 1 && raw[0] == 0 ? 1 : 0;
            length = new byte[raw.length - skip + 1];
            length[0] = (byte) (0x80 | (raw.length - skip));
            System.arraycopy(raw, skip, length, 1, raw.length - skip);
        }
        return concat(new byte[] { (byte) tag }, length, body);
    }

    private static byte[] seq(byte[]... parts) { return der(0x30, parts); }
    private static byte[] set(byte[]... parts) { return der(0x31, parts); }
    private static byte[] integer(byte[] value) { return der(0x02, value); }

    private static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            long v = Long.parseLong(parts[i]);
            java.io.ByteArrayOutputStream chunk = new java.io.ByteArrayOutputStream();
            chunk.write((int) (v & 0x7f));
            v >>>= 7;
            while (v > 0) { chunk.write((int) ((v & 0x7f) | 0x80)); v >>>= 7; }
            byte[] bytes = chunk.toByteArray();
            for (int j = bytes.length - 1; j >= 0; j--) out.write(bytes[j]);
        }
        return der(0x06, out.toByteArray());
    }

    private static byte[] concat(byte[]... parts) {
        int size = 0;
        for (byte[] p : parts) size += p.length;
        byte[] out = new byte[size];
        int pos = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, pos, p.length); pos += p.length; }
        return out;
    }

    @Test("Given a PKCS12 keystore with a private key entry; when I load TLS credentials with an inline password; then a TLS context is created and diagnostics omit the secret; when I supply the password through a file or an environment variable; then the credential source is reported accurately; when the password is wrong or missing or the keystore has no private key; then loading fails without exposing secrets")
    public void tlsCredentialSourcesAndValidation() throws Exception {
        String secret = "p12-s3cr3t-pass";
        Path file = keystore(secret);
        TlsCredentials inline = TlsCredentials.load(ServerConfig.builder()
                .tlsEnabled(true).tlsKeystore(file.toString()).tlsKeystorePassword(secret).build());
        isTrue(inline.sslContext() != null);
        eq(inline.passwordSource(), TlsCredentials.PasswordSource.INLINE);
        eq(inline.keyEntries(), 1);
        isFalse(inline.describe().contains(secret), "secret leaked in diagnostics");
        isTrue(inline.describe().contains("keyEntries=1"), inline.describe());

        Path secretFile = tempFile("tls.password", secret + "\n");
        TlsCredentials fromFile = TlsCredentials.load(ServerConfig.builder()
                .tlsEnabled(true).tlsKeystore(file.toString())
                .tlsKeystorePassword("file:" + secretFile).build());
        eq(fromFile.passwordSource(), TlsCredentials.PasswordSource.FILE);
        isFalse(fromFile.describe().contains(secret), "secret leaked in file diagnostics");

        String env = System.getenv("PATH");
        if (env != null && !env.isBlank()) {
            Path envKeystore = keystore(env);
            TlsCredentials fromEnv = TlsCredentials.load(ServerConfig.builder()
                    .tlsEnabled(true).tlsKeystore(envKeystore.toString())
                    .tlsKeystorePassword("env:PATH").build());
            eq(fromEnv.passwordSource(), TlsCredentials.PasswordSource.ENV);
            isFalse(fromEnv.describe().contains(env), "env secret leaked in diagnostics");
        }

        throwsOf(IllegalArgumentException.class, () -> TlsCredentials.load(ServerConfig.builder()
                .tlsEnabled(true).tlsKeystore(file.toString()).tlsKeystorePassword("wrong-secret").build()));
        throwsOf(IllegalArgumentException.class, () -> TlsCredentials.load(ServerConfig.builder()
                .tlsEnabled(true).tlsKeystore(file.toString()).build()));
        throwsOf(IllegalArgumentException.class, () -> TlsCredentials.load(ServerConfig.builder()
                .tlsEnabled(true).tlsKeystore(file.toString())
                .tlsKeystorePassword("file:/nonexistent/jodoo-tls-pass").build()));
        throwsOf(IllegalArgumentException.class, () -> TlsCredentials.load(ServerConfig.builder()
                .tlsEnabled(true).tlsKeystore(file.toString())
                .tlsKeystorePassword("env:LOWER_CASE").build()));
        isTrue(TlsCredentials.load(ServerConfig.defaults()) == null);
    }
}
