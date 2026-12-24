package jodoo.core.module;

import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;
import jodoo.core.ir.IrModuleDefs;
import jodoo.core.ir.IrModuleService;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bridges the Odoo module lifecycle ({@link ModuleManager}) and the ir.module*
 * metadata models: projects the catalog into records on every lifecycle change
 * and routes immediate install/uninstall/upgrade buttons to {@link ModuleManager}.
 */
public final class ModuleMetaAdmin implements IrModuleService.Catalog {
    public record RpcOutcome(Object result, boolean handled) {}
    public static final RpcOutcome PASSTHROUGH = new RpcOutcome(null, false);

    private final RegistryManager manager;
    private final Store store;
    private final ModuleManager modules;

    public ModuleMetaAdmin(RegistryManager manager, Store store, ModuleManager modules) {
        for (String name : IrModuleDefs.names())
            if (manager.current().model(name) == null)
                throw new IllegalArgumentException("IR module model not registered: " + name);
        this.manager = manager;
        this.store = store;
        this.modules = modules;
        modules.onChange(m -> sync());
        sync();
    }

    @Override
    public List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        for (ModuleInfo info : modules.modules()) {
            ModuleManifest m = modules.manifest(info.name());
            out.add(new Entry(info.name(), info.version(), m.summary, m.shortDesc,
                    m.description, m.author, m.license, m.category, m.application,
                    m.autoInstall, info.state() == ModuleState.INSTALLED,
                    info.installable(), info.sequence(), info.icon(),
                    m.depends, m.excludes));
        }
        return out;
    }

    /** Re-projects the catalog into ir.module* records; safe to call repeatedly. */
    public synchronized Map<String, Integer> sync() {
        try {
            return IrModuleService.sync(Env.bootstrap(manager.current(), store), this);
        } catch (Exception e) {
            throw new IllegalStateException("ir.module* projection failed: " + e.getMessage(), e);
        }
    }

    /** Routes ir.module* semantic methods; returns PASSTHROUGH for unrelated calls. */
    public RpcOutcome handleRpc(Env env, String model, String method, List<?> args) throws Exception {
        if (!IrModuleDefs.isIrModuleModel(model)) return PASSTHROUGH;
        if (IrModuleDefs.IR_MODULE_MODULE.equals(model)) {
            switch (method) {
                case "button_immediate_install" -> {
                    modules.install(List.of(moduleName(env, args)));
                    return new RpcOutcome(true, true);
                }
                case "button_immediate_uninstall" -> {
                    modules.uninstall(moduleName(env, args));
                    return new RpcOutcome(true, true);
                }
                case "button_immediate_upgrade" -> {
                    modules.upgrade(moduleName(env, args));
                    return new RpcOutcome(true, true);
                }
                default -> { /* pending state buttons and all_dependencies */ }
            }
        }
        IrModuleService.RpcOutcome outcome = IrModuleService.handleRpc(env, model, method, args);
        return outcome.handled() ? new RpcOutcome(outcome.result(), true) : PASSTHROUGH;
    }

    /** Handles /admin module metadata actions; returns null for unknown actions. */
    public Map<String, Object> handle(String action, Map<String, Object> req) {
        if (!"sync_ir_modules".equals(action)) return null;
        Map<String, Object> out = new LinkedHashMap<>(sync());
        out.put("generation", manager.generation());
        return out;
    }

    private static String moduleName(Env env, List<?> args) throws Exception {
        List<Integer> ids = new ArrayList<>();
        if (!args.isEmpty() && args.get(0) instanceof List<?> l) {
            for (Object x : l) ids.add(((Number) x).intValue());
        } else if (!args.isEmpty()) {
            ids.add(((Number) args.get(0)).intValue());
        }
        if (ids.isEmpty()) throw new IllegalArgumentException("module ids are required");
        Object name = env.read(IrModuleDefs.IR_MODULE_MODULE, ids.get(0), "name");
        if (name == null) throw new IllegalArgumentException("missing ir.module.module row #" + ids.get(0));
        return String.valueOf(name);
    }
}
