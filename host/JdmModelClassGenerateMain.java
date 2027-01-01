import jodoo.core.module.JdmModelClassGenerator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Host-side CLI converting declarative ModelDef JSON into JDM model class Java
 * source. Input is a JSON array produced by {@code DeclarativeModelDefCodec.encode}.
 *
 * <p>Usage: java -cp out JdmModelClassGenerateMain
 *   --input <file|-> --output <dir> [--package <pkg>] [--comodel <model=FQCN>] [--no-stubs] [--strict]
 */
public final class JdmModelClassGenerateMain {
    private JdmModelClassGenerateMain() {}

    public static void main(String[] args) throws IOException {
        String input = null;
        String output = null;
        JdmModelClassGenerator.Options options = JdmModelClassGenerator.Options.defaults();
        Map<String, String> comodels = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--input" -> input = args[++i];
                case "--output" -> output = args[++i];
                case "--package" -> options = options.withPackageName(args[++i]);
                case "--comodel" -> {
                    String entry = args[++i];
                    int eq = entry.indexOf('=');
                    if (eq <= 0 || eq == entry.length() - 1)
                        throw new IllegalArgumentException("invalid --comodel entry: " + entry);
                    comodels.put(entry.substring(0, eq), entry.substring(eq + 1));
                }
                case "--no-stubs" -> options = options.withEmitMethodStubs(false);
                case "--strict" -> options = options.withStrict(true);
                case "--help" -> {
                    System.out.println("Usage: JdmModelClassGenerateMain --input <file|-> --output <dir>"
                            + " [--package <pkg>] [--comodel <model=FQCN>] [--no-stubs] [--strict]");
                    return;
                }
                default -> throw new IllegalArgumentException("unknown option: " + args[i]);
            }
        }
        if (input == null || output == null)
            throw new IllegalArgumentException("--input and --output are required");
        if (!comodels.isEmpty()) options = options.withComodelClasses(comodels);
        String json = "-".equals(input)
                ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8)
                : Files.readString(Path.of(input), StandardCharsets.UTF_8);
        List<JdmModelClassGenerator.GeneratedClass> generated =
                JdmModelClassGenerator.generateJson(json, options);
        Path dir = Path.of(output);
        Files.createDirectories(dir);
        int warnings = 0;
        for (JdmModelClassGenerator.GeneratedClass cls : generated) {
            Files.writeString(dir.resolve(cls.className() + ".java"), cls.source(), StandardCharsets.UTF_8);
            for (String warning : cls.warnings()) {
                System.err.println("warning: " + warning);
                warnings++;
            }
            System.out.println(cls.modelName() + " -> " + dir.resolve(cls.className() + ".java"));
        }
        System.out.println("generated " + generated.size() + " class(es), " + warnings + " warning(s)");
    }
}
