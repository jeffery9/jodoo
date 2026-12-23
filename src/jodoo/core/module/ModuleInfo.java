package jodoo.core.module;

import java.util.List;

/** Public read-only view of one module in the catalog. */
public record ModuleInfo(String name, String version, ModuleState state,
                         List<String> depends, boolean autoInstall,
                         int modelCount, int dataCount) {
    public ModuleInfo {
        depends = List.copyOf(depends);
    }
}
