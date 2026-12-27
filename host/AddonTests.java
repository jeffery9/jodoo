package jodoo.host;

import jodoo.core.module.AddonPackage;

import java.util.List;

/** Emits declared addon test paths for the shell test entry points. */
public final class AddonTests {
    private AddonTests() {}

    public static void main(String[] args) {
        String kind = args.length > 0 ? args[0] : "";
        if (!kind.equals("java") && !kind.equals("js") && !kind.equals("features"))
            throw new IllegalArgumentException("usage: AddonTests <java|js|features>");
        for (String addon : AddonPackage.testAddons()) {
            AddonPackage.TestPaths paths = AddonPackage.tests(addon);
            List<String> selected = switch (kind) {
                case "java" -> paths.java();
                case "js" -> paths.js();
                default -> paths.features();
            };
            for (String path : selected)
                System.out.println("addons/" + addon + "/" + path);
        }
    }
}
