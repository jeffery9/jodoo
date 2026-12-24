package jodoo.core.module;

import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Maps /admin module actions to {@link ModuleManager} and builds introspection payloads. */
public final class ModuleAdmin {
    private final RegistryManager manager;
    private final ModuleManager modules;

    public ModuleAdmin(RegistryManager manager, ModuleManager modules) {
        this.manager = manager;
        this.modules = modules;
    }

    /** Returns null when the action does not belong to the module lifecycle. */
    public Map<String, Object> handle(String action, Map<String, Object> req) {
        return switch (action == null ? "" : action) {
            case "get_modules" -> introspect();
            case "register_module" -> {
                ModuleManifest m = ModuleSpec.fromMap(asMap(req.get("module")));
                modules.register(m);
                yield Map.of("registered", m.name, "version", m.version,
                        "generation", manager.generation());
            }
            case "update_module" -> {
                ModuleManifest m = ModuleSpec.fromMap(asMap(req.get("module")));
                Registry reg = modules.update(m);
                yield Map.of("updated", m.name, "generation", reg.generation,
                        "models", reg.models.size());
            }
            case "install_module", "enable_module" -> {
                List<String> names = req.containsKey("modules") ? strings(req.get("modules"))
                        : List.of(requireName(str(req.get("module"))));
                List<String> installed = modules.install(names);
                yield Map.of("installed", installed, "generation", manager.generation(),
                        "models", manager.current().models.size());
            }
            case "uninstall_module", "disable_module" -> {
                String name = requireName(str(req.get("module")));
                Registry reg = modules.uninstall(name);
                yield Map.of("uninstalled", name, "generation", reg.generation,
                        "models", reg.models.size());
            }
            case "upgrade_module" -> {
                String name = requireName(str(req.get("module")));
                Registry reg = modules.upgrade(name);
                yield Map.of("upgraded", name, "generation", reg.generation,
                        "models", reg.models.size());
            }
            case "install_auto" -> {
                List<String> installed = modules.installAuto();
                yield Map.of("installed", installed, "generation", manager.generation(),
                        "models", manager.current().models.size());
            }
            default -> null;
        };
    }

    public Map<String, Object> introspect() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generation", manager.generation());
        out.put("installed", modules.installed());
        List<Map<String, Object>> infos = new ArrayList<>();
        for (ModuleInfo i : modules.modules()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", i.name());
            e.put("version", i.version());
            e.put("state", i.state().name().toLowerCase(Locale.ROOT));
            e.put("depends", i.depends());
            e.put("auto_install", i.autoInstall());
            e.put("installable", i.installable());
            e.put("sequence", i.sequence());
            e.put("icon", i.icon());
            e.put("models", i.modelCount());
            e.put("data", i.dataCount());
            infos.add(e);
        }
        out.put("modules", infos);
        return out;
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("module name is required");
        return name;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }
}
