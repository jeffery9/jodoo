package jodoo.host;

import jodoo.core.module.AddonPackage;

/** Emits declared addon test paths for the shell test entry points. */
public final class AddonTests {
    private AddonTests() {}

    public static void main(String[] args) {
        String kind = args.length > 0 ? args[0] : "";
        if (!kind.equals("java") && !kind.equals("js"))
            throw new IllegalArgumentException("usage: AddonTests <java|js>");
        for (String addon : AddonPackage.testAddons()) {
            AddonPackage.TestPaths paths = AddonPackage.tests(addon);
            for (String path : kind.equals("java") ? paths.java() : paths.js())
                System.out.println("addons/" + addon + "/" + path);
        }
    }
}
