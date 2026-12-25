package jodoo.core.bdd;

import jodoo.core.config.ConfigCodec;
import jodoo.core.config.JodooConfig;
import jodoo.core.test.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/config_formats.feature. */
public class ConfigFormatsBddTest {

    private static Path tempFile(String name, String content) throws Exception {
        Path dir = Files.createTempDirectory("jodoo-config-test-");
        Path file = dir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        file.toFile().deleteOnExit();
        dir.toFile().deleteOnExit();
        return file;
    }

    @Test("Given a UTF-8 JSON config file with nested server and ai sections; when I load it through JodooConfig; then the effective values match the equivalent properties file")
    public void jsonNestedAndFlatKeys() throws Exception {
        Path json = tempFile("jodoo.json", """
                {
                  "server": { "port": 8169, "authMode": "user" },
                  "ai": { "enabled": true, "provider": { "model": "demo-model", "endpoint": "http://127.0.0.1:9000/v1/chat/completions" } },
                  "bus.enabled": true
                }
                """);
        JodooConfig cfg = JodooConfig.load(json);
        eq(cfg.server().port(), 8169);
        eq(cfg.server().authMode(), "user");
        isTrue(cfg.server().aiEnabled());
        eq(cfg.server().aiModel(), "demo-model");
        isTrue(cfg.server().busEnabled());
        throwsOf(IllegalArgumentException.class, () -> ConfigCodec.parseJson("{\"server\": [1,2]}"));
        throwsOf(IllegalArgumentException.class, () -> ConfigCodec.parseJson("{\"server\": "));
    }

    @Test("Given a UTF-8 TOML config file with server and ai.provider tables; when I load it through JodooConfig; then table keys and scalar values are resolved strictly")
    public void tomlTablesAndComments() throws Exception {
        Path toml = tempFile("jodoo.toml", """
                # comment line
                [server]
                port = 8170 # inline comment
                authMode = "user"
                [ai]
                enabled = true
                [ai.provider]
                model = 'demo-model'
                endpoint = "http://127.0.0.1:9000/v1/chat/completions"
                """);
        JodooConfig cfg = JodooConfig.load(toml);
        eq(cfg.server().port(), 8170);
        eq(cfg.server().authMode(), "user");
        isTrue(cfg.server().aiEnabled());
        eq(cfg.server().aiModel(), "demo-model");
        throwsOf(IllegalArgumentException.class,
                () -> ConfigCodec.parseToml("[[server]]\nport = 1"));
    }

    @Test("Given a UTF-8 YAML config file with nested server and bus sections; when I load it through JodooConfig; then nested keys and quoted values are resolved strictly")
    public void yamlIndentationAndQuotes() throws Exception {
        Path yaml = tempFile("jodoo.yaml", """
                server:
                  port: 8171
                  authMode: "user"
                  dbFilter: '^demo_.*'
                bus:
                  enabled: true
                """);
        JodooConfig cfg = JodooConfig.load(yaml);
        eq(cfg.server().port(), 8171);
        eq(cfg.server().authMode(), "user");
        eq(cfg.server().dbFilter(), "^demo_.*");
        isTrue(cfg.server().busEnabled());
        throwsOf(IllegalArgumentException.class, () -> ConfigCodec.parseYaml("server:\n\tport: 1"));
        throwsOf(IllegalArgumentException.class, () -> ConfigCodec.parseYaml("server:\n  - port: 1"));
    }

    @Test("Given a config file containing a keystore password and an AI API key; when I mask the effective properties; then both secrets are replaced while all other keys stay visible")
    public void secretMaskingAndPrecedence() throws Exception {
        Path yaml = tempFile("secret.yaml", """
                server:
                  tlsKeystorePassword: "s3cr3t"
                ai:
                  provider:
                    apiKey: "sk-top-secret"
                    endpoint: "http://127.0.0.1:9000/v1/chat/completions"
                  enabled: true
                """);
        JodooConfig cfg = JodooConfig.load(yaml);
        eq(cfg.server().tlsKeystorePassword(), "s3cr3t");
        eq(cfg.server().aiApiKey(), "sk-top-secret");
        Properties masked = ConfigCodec.mask(cfg.toProperties());
        eq(masked.getProperty("server.tlsKeystorePassword"), ConfigCodec.MASK);
        eq(masked.getProperty("ai.provider.apiKey"), ConfigCodec.MASK);
        eq(masked.getProperty("server.authMode"), cfg.server().authMode());
        Path unknown = tempFile("unknown.json", "{\"server\": {\"nope\": 1}}");
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.load(unknown));
    }

    @Test("Given a JSON config file with a secret key and a host classpath; when I run JodooServerMain with --check and --server.port override; then the printed port is overridden and the secret is masked")
    public void hostCliCheckAndOverrides() throws Exception {
        Path json = tempFile("host.json", """
                {
                  "server": { "port": 8199, "tlsKeystorePassword": "hidden-pass" },
                  "ai": { "provider": { "apiKey": "hidden-key" } }
                }
                """);
        List<String> cmd = new ArrayList<>(List.of(
                System.getProperty("java.home") + "/bin/java",
                "-cp", System.getProperty("java.class.path"),
                "jodoo.host.JodooServerMain", "--check",
                "--config", json.toString(),
                "--server.port=8205"));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        eq(p.waitFor(), 0);
        isTrue(output.contains("server.port=8205"), "missing CLI override: " + output);
        isTrue(output.contains("server.tlsKeystorePassword=" + ConfigCodec.MASK), "password not masked");
        isTrue(output.contains("ai.provider.apiKey=" + ConfigCodec.MASK), "api key not masked");
        isFalse(output.contains("hidden-pass") || output.contains("hidden-key"), "secret leaked");
    }
}
