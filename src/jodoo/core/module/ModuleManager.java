package jodoo.core.module;

import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.ir.IrModuleDefs;
import jodoo.core.ir.ServerActionHandler;
import jodoo.core.module.ModuleManifest.DataRow;
import jodoo.core.module.ModuleManifest.XmlRef;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Odoo-style business module lifecycle: register declarations, install/enable
 * on demand with dependency topology, upgrade, uninstall with reverse-dependency
 * protection, and auto_install. Each operation publishes one atomic Registry
 * generation through {@link RegistryManager}.
 */
public final class ModuleManager {
    private record DataRef(String model, int id) {}

    private final RegistryManager manager;
    private final Store store;
    private final Map<String, ModuleManifest> catalog = new LinkedHashMap<>();
    private final Set<String> installed = new LinkedHashSet<>();
    private final Map<String, List<DataRef>> installedData = new LinkedHashMap<>();
    private final List<Consumer<ModuleManager>> listeners = new ArrayList<>();
    private List<String> installOrder = new ArrayList<>();
    private Set<String> skipDataOnInstall = Set.of();

    public ModuleManager(RegistryManager manager, Store store) {
        this.manager = manager;
        this.store = store;
    }

    public RegistryManager registryManager() { return manager; }
    public Registry current() { return manager.current(); }
    public long generation() { return manager.generation(); }
    public List<String> installed() { return List.copyOf(installOrder); }

    /** Registers a listener notified after every successful catalog or lifecycle change. */
    public synchronized ModuleManager onChange(Consumer<ModuleManager> listener) {
        listeners.add(listener);
        return this;
    }

    /** Returns the immutable declaration of a registered module. */
    public synchronized ModuleManifest manifest(String name) {
        requireRegistered(name);
        return catalog.get(name);
    }

    private void notifyChange() {
        for (Consumer<ModuleManager> listener : listeners) listener.accept(this);
    }

    /** Registers a module declaration without installing it. */
    public synchronized ModuleManager register(ModuleManifest manifest) {
        ModuleManifest m = manifest.attributed();
        if (catalog.containsKey(m.name))
            throw new IllegalArgumentException("module already registered: " + m.name);
        catalog.put(m.name, m);
        notifyChange();
        return this;
    }

    /** Replaces a declaration (upgrade of code/version) and upgrades it if installed. */
    public synchronized Registry update(ModuleManifest manifest) {
        ModuleManifest m = manifest.attributed();
        if (!catalog.containsKey(m.name))
            throw new IllegalArgumentException("unknown module: " + m.name);
        catalog.put(m.name, m);
        if (installed.contains(m.name)) return upgrade(m.name);
        notifyChange();
        return manager.current();
    }

    /** Installs targets plus their transitive dependencies in one atomic generation. */
    public synchronized List<String> install(String... names) { return install(List.of(names)); }

    public synchronized List<String> install(Collection<String> names) {
        List<String> order = ModuleGraph.order(catalog, names);
        List<String> fresh = new ArrayList<>();
        for (String name : order) if (!installed.contains(name)) fresh.add(name);
        if (fresh.isEmpty()) return List.of();
        for (String name : fresh) {
            ModuleManifest m = catalog.get(name);
            if (!m.installable)
                throw new IllegalArgumentException("module is not installable: " + name);
            for (String excl : m.excludes)
                if (installed.contains(excl) || fresh.contains(excl))
                    throw new IllegalStateException("module " + name + " excludes " + excl);
        }

        Registry previous = manager.current();
        List<ModelDef> previousDefs = defsFor(installOrder);
        List<String> nextOrder = new ArrayList<>(installOrder);
        nextOrder.addAll(fresh);
        for (String name : fresh)
            for (ModuleHook hook : hooksFor(name))
                hook.preInit(bootstrapEnv(previous));
        Registry next;
        try {
            next = manager.setModuleDefs(defsFor(nextOrder), handlersFor(nextOrder), aiFor(nextOrder));
        } catch (RuntimeException e) {
            manager.rollback(previous, previousDefs);
            throw e;
        }
        Map<String, List<DataRef>> created = new LinkedHashMap<>();
        try {
            Env env = Env.bootstrap(next, store, Env.SUPERUSER_ID, null,
                    manager.bootstrapLedger());
            for (String name : fresh) {
                List<DataRef> refs = new ArrayList<>();
                if (!skipDataOnInstall.contains(name))
                    applyRows(env, name, catalog.get(name).data, refs);
                created.put(name, refs);
            }
        } catch (Exception e) {
            for (List<DataRef> refs : created.values())
                for (int i = refs.size() - 1; i >= 0; i--)
                    store.delete(refs.get(i).model(), refs.get(i).id());
            manager.rollback(previous, previousDefs);
            throw new IllegalStateException("module installation failed: " + e.getMessage(), e);
        }
        installOrder = nextOrder;
        installed.addAll(fresh);
        installedData.putAll(created);
        refreshTrackHook();
        Env postEnv = bootstrapEnv(next);
        for (String name : fresh)
            for (ModuleHook hook : hooksFor(name)) hook.postInit(postEnv);
        notifyChange();
        return fresh;
    }

    /** Alias of install for Odoo's "install / enable" workflow. */
    public synchronized List<String> enable(String... names) { return install(names); }

    /** Installs all modules marked auto_install (plus their dependencies). */
    public synchronized List<String> installAuto() { return installAuto(List.of()); }

    /**
     * Installs auto_install modules except those explicitly excluded, such as
     * modules an operator has disabled in a persisted catalog.
     */
    public synchronized List<String> installAuto(Collection<String> excluded) {
        Set<String> blocked = new LinkedHashSet<>(excluded);
        blocked.addAll(persistedInstalled());
        List<String> auto = new ArrayList<>();
        for (ModuleManifest m : catalog.values())
            if (m.autoInstall && m.installable && !installed.contains(m.name)
                    && !blocked.contains(m.name)) auto.add(m.name);
        return install(auto);
    }

    /** Module names already installed in the persisted catalog, restored without re-applying data. */
    private Set<String> persistedInstalled() {
        Set<String> out = new LinkedHashSet<>();
        if (manager.current().model(IrModuleDefs.IR_MODULE_MODULE) == null) return out;
        for (int id : store.ids(IrModuleDefs.IR_MODULE_MODULE)) {
            Map<String, Object> row = store.get(IrModuleDefs.IR_MODULE_MODULE, id);
            if (row == null || row.get("name") == null) continue;
            if ("installed".equals(String.valueOf(row.get("state"))))
                out.add(String.valueOf(row.get("name")));
        }
        return out;
    }

    /**
     * Restores persisted module enablement from {@code ir.module.module}. On a
     * fresh store with no catalog rows, auto_install modules are installed; on
     * restart, an explicitly uninstalled module stays disabled even when its
     * manifest declares auto_install.
     */
    public synchronized List<String> restore(Store store) {
        if (manager.current().model(IrModuleDefs.IR_MODULE_MODULE) == null)
            return installAuto();
        List<String> wanted = new ArrayList<>();
        Set<String> disabled = new LinkedHashSet<>();
        boolean hasRows = false;
        for (int id : store.ids(IrModuleDefs.IR_MODULE_MODULE)) {
            Map<String, Object> row = store.get(IrModuleDefs.IR_MODULE_MODULE, id);
            if (row == null) continue;
            hasRows = true;
            Object name = row.get("name");
            if (name == null || !catalog.containsKey(String.valueOf(name))) continue;
            String state = row.get("state") == null ? "" : String.valueOf(row.get("state"));
            if ("installed".equals(state)) wanted.add(String.valueOf(name));
            else disabled.add(String.valueOf(name));
        }
        if (!hasRows) return installAuto();
        List<String> restored;
        Set<String> previousSkip = skipDataOnInstall;
        skipDataOnInstall = new LinkedHashSet<>(wanted);
        try {
            restored = install(wanted);
        } finally {
            skipDataOnInstall = previousSkip;
        }
        List<String> auto = installAuto(disabled);
        if (auto.isEmpty()) return restored;
        List<String> all = new ArrayList<>(restored);
        all.addAll(auto);
        return all;
    }

    /** Loads an installed module's demo data on demand, as Odoo does in demo mode. */
    public synchronized int installDemo(String name) {
        requireRegistered(name);
        if (!installed.contains(name))
            throw new IllegalArgumentException("module not installed: " + name);
        List<DataRow> demo = catalog.get(name).demo;
        if (demo.isEmpty()) return 0;
        List<DataRef> refs = new ArrayList<>();
        try {
            applyRows(Env.bootstrap(manager.current(), store, Env.SUPERUSER_ID,
                    null, manager.bootstrapLedger()), name, demo, refs);
        } catch (Exception e) {
            for (int i = refs.size() - 1; i >= 0; i--)
                store.delete(refs.get(i).model(), refs.get(i).id());
            throw new IllegalStateException("module demo installation failed: " + e.getMessage(), e);
        }
        installedData.computeIfAbsent(name, k -> new ArrayList<>()).addAll(refs);
        return refs.size();
    }

    /** Uninstalls a module, rejecting any installed module that depends on it. */
    public synchronized Registry uninstall(String name) {
        requireRegistered(name);
        if (!installed.contains(name))
            throw new IllegalArgumentException("module not installed: " + name);
        List<String> dependents = ModuleGraph.installedDependents(catalog, installed, name);
        if (!dependents.isEmpty())
            throw new IllegalStateException("cannot uninstall " + name + ": required by " + dependents);

        Registry previous = manager.current();
        List<ModelDef> previousDefs = defsFor(installOrder);
        for (ModuleHook hook : hooksFor(name))
            hook.uninstall(bootstrapEnv(previous));
        List<String> nextOrder = new ArrayList<>(installOrder);
        nextOrder.remove(name);
        Registry next;
        try {
            Env cleanup = Env.bootstrap(previous, store, Env.SUPERUSER_ID, null,
                    manager.bootstrapLedger());
            // Delete owned rows through Env so ondelete propagates to external references
            // and a RESTRICT failure rolls back the whole data cleanup atomically.
            next = cleanup.inTransaction(() -> {
                for (String model : ownedModels(name)) {
                    if (previous.model(model) == null) continue;
                    List<Integer> ids = store.ids(model);
                    if (!ids.isEmpty()) cleanup.unlink(model, ids, true);
                }
                List<DataRef> refs = installedData.get(name);
                if (refs != null)
                    for (int i = refs.size() - 1; i >= 0; i--) {
                        DataRef ref = refs.get(i);
                        if (previous.model(ref.model()) == null) continue;
                        if (store.get(ref.model(), ref.id()) != null)
                            cleanup.unlink(ref.model(), List.of(ref.id()), true);
                    }
                return manager.setModuleDefs(defsFor(nextOrder), handlersFor(nextOrder), aiFor(nextOrder));
            });
        } catch (Exception e) {
            manager.rollback(previous, previousDefs);
            throw new IllegalStateException("module uninstall failed: " + e.getMessage(), e);
        }
        installedData.remove(name);
        installOrder = nextOrder;
        installed.remove(name);
        refreshTrackHook();
        notifyChange();
        return next;
    }

    /** Alias of uninstall. */
    public synchronized Registry disable(String name) { return uninstall(name); }

    /** Re-publishes module metadata and reloads xmlid data rows (skipping noupdate). */
    public synchronized Registry upgrade(String name) {
        requireRegistered(name);
        if (!installed.contains(name))
            throw new IllegalArgumentException("module not installed: " + name);
        Registry previous = manager.current();
        List<ModelDef> previousDefs = defsFor(installOrder);
        List<DataRef> created = new ArrayList<>();
        try {
            Registry next = manager.setModuleDefs(defsFor(installOrder),
                    handlersFor(installOrder), aiFor(installOrder));
            Env env = Env.bootstrap(next, store, Env.SUPERUSER_ID, null,
                    manager.bootstrapLedger());
            for (DataRow row : catalog.get(name).data) {
                if (row.xmlId() == null) continue;
                String complete = name + "." + row.xmlId();
                XmlIds.Ref existing = XmlIds.find(env, complete);
                if (existing != null && (existing.noupdate() || row.noupdate())) {
                    if (row.noupdate() && !existing.noupdate())
                        XmlIds.register(env, complete, existing.model(), existing.resId(), true);
                    continue;
                }
                if (existing != null) {
                    env.write(existing.model(), List.of(existing.resId()),
                            resolveValues(env, name, row.model(), row.values()));
                } else {
                    int id = env.create(row.model(), resolveValues(env, name, row.model(), row.values()));
                    XmlIds.Ref xid = XmlIds.register(env, complete, row.model(), id, row.noupdate());
                    created.add(new DataRef(row.model(), id));
                    created.add(new DataRef(XmlIds.MODEL, xid.rowId()));
                }
            }
            if (!created.isEmpty())
                installedData.computeIfAbsent(name, k -> new ArrayList<>()).addAll(created);
            for (ModuleHook hook : hooksFor(name))
                hook.postInit(Env.bootstrap(manager.current(), store,
                        Env.SUPERUSER_ID, null, manager.bootstrapLedger()));
            notifyChange();
            return manager.current();
        } catch (Exception e) {
            for (int i = created.size() - 1; i >= 0; i--)
                store.delete(created.get(i).model(), created.get(i).id());
            manager.rollback(previous, previousDefs);
            throw new IllegalStateException("module upgrade failed: " + e.getMessage(), e);
        }
    }

    public synchronized ModuleInfo info(String name) {
        requireRegistered(name);
        ModuleManifest m = catalog.get(name);
        return new ModuleInfo(m.name, m.version,
                installed.contains(name) ? ModuleState.INSTALLED : ModuleState.UNINSTALLED,
                m.installable, m.sequence, m.icon,
                m.depends, m.autoInstall, m.models.size(), m.data.size());
    }

    public synchronized List<ModuleInfo> modules() {
        List<ModuleInfo> out = new ArrayList<>();
        for (String name : catalog.keySet()) out.add(info(name));
        return out;
    }

    private void requireRegistered(String name) {
        if (!catalog.containsKey(name))
            throw new IllegalArgumentException("unknown module: " + name);
    }

    private Set<String> ownedModels(String name) {
        Set<String> out = new LinkedHashSet<>();
        for (ModelDef d : catalog.get(name).models)
            if (!d.name.isEmpty() && name.equals(d.module)) out.add(d.name);
        for (AddonCode.ModelSpec spec : AddonPackage.codeModels(name))
            out.add(spec.name());
        for (ModelDef d : ModelClassCompiler.compile(name, AddonPackage.modelClasses(name)))
            if (!d.name.isEmpty()) out.add(d.name);
        return out;
    }

    /** Resolves compiled addon code only when a module is activated or withdrawn. */
    private List<ModuleHook> hooksFor(String name) {
        List<ModuleHook> out = new ArrayList<>(catalog.get(name).hooks);
        out.addAll(AddonPackage.code(name));
        return out;
    }

    /** Publishes the first installed addon's tracked-diff hook, or clears it. */
    private void refreshTrackHook() {
        jodoo.core.meta.TrackHook hook = null;
        for (String name : installOrder) {
            for (ModuleHook candidate : hooksFor(name)) {
                if (candidate instanceof TrackHookProvider provider) {
                    hook = provider.trackHook();
                    if (hook != null) break;
                }
            }
            if (hook != null) break;
        }
        manager.trackHook(hook);
    }

    private Env bootstrapEnv(Registry reg) {
        try {
            return Env.bootstrap(reg, store, Env.SUPERUSER_ID, null,
                    manager.bootstrapLedger());
        } catch (Exception e) {
            throw new IllegalStateException("cannot bootstrap module hook env", e);
        }
    }

    /** Creates one module's data rows and records their refs for uninstall cleanup. */
    private void applyRows(Env env, String module, List<DataRow> rows, List<DataRef> refs)
            throws Exception {
        for (DataRow row : rows) {
            int id = env.create(row.model(), resolveValues(env, module, row.model(), row.values()));
            refs.add(new DataRef(row.model(), id));
            if (row.xmlId() != null) {
                XmlIds.Ref xid = XmlIds.register(env, module + "." + row.xmlId(),
                        row.model(), id, row.noupdate());
                refs.add(new DataRef(XmlIds.MODEL, xid.rowId()));
            }
        }
    }

    /** Resolves Odoo-style {@link XmlRef} values and coerces XML text into field types. */
    private Map<String, Object> resolveValues(Env env, String module, String model,
                                              Map<String, Object> values) {
        if (values.isEmpty()) return values;
        Map<String, Object> out = new LinkedHashMap<>(values);
        for (Map.Entry<String, Object> e : out.entrySet()) {
            Object v = e.getValue();
            if (v instanceof XmlRef ref) {
                String complete = ref.xmlId().startsWith(".") ? module + ref.xmlId()
                        : !ref.xmlId().contains(".") ? module + "." + ref.xmlId() : ref.xmlId();
                XmlIds.Ref target = XmlIds.find(env, complete);
                if (target == null)
                    throw new IllegalArgumentException("unresolved xmlid reference: " + complete);
                FieldDef f = env.reg.model(model) == null ? null
                        : env.reg.model(model).fields.get(e.getKey());
                boolean relationalId = f != null && (f.type == FieldType.MANY2ONE
                        || f.type == FieldType.ONE2MANY || f.type == FieldType.MANY2MANY);
                e.setValue(relationalId ? target.resId() : target.model() + "," + target.resId());
            } else if (v instanceof String s) {
                FieldDef f = env.reg.model(model) == null ? null
                        : env.reg.model(model).fields.get(e.getKey());
                if (f == null) continue;
                e.setValue(coerceXml(f, s));
            }
        }
        return out;
    }

    private static Object coerceXml(FieldDef f, String s) {
        return switch (f.type) {
            case INTEGER -> Integer.valueOf(s.trim());
            case FLOAT -> Double.valueOf(s.trim());
            case BOOLEAN -> "true".equalsIgnoreCase(s.trim()) || "1".equals(s.trim())
                    || "on".equalsIgnoreCase(s.trim());
            case MANY2ONE -> s.isBlank() ? null : Integer.valueOf(s.trim());
            default -> s;
        };
    }

    /** Resolves compiled server action handlers for the given install order. */
    private Map<String, ServerActionHandler> handlersFor(List<String> order) {
        return AddonPackage.serverActionHandlers(order);
    }

    /** Resolves the generation-scoped addon AI SPI table for the given install order. */
    private AiContributions aiFor(List<String> order) {
        return AddonPackage.aiContributions(order);
    }

    private List<ModelDef> defsFor(List<String> order) {
        List<ModelDef> out = new ArrayList<>();
        for (String name : order) {
            out.addAll(catalog.get(name).models);
            for (AddonCode.ModelSpec spec : AddonPackage.codeModels(name)) {
                ModelDef.Builder b = ModelDef.define(name, spec.name());
                if (spec.abstractModel()) b.mixin();
                if (spec.recName() != null) b.recName(spec.recName());
                for (String parent : spec.inherit()) b.inherit(parent);
                for (FieldDef f : spec.fields()) b.field(f);
                for (jodoo.core.meta.SqlConstraintDef sc : spec.sqlConstraints())
                    b.sqlConstraint(sc.name(), sc.fields(), sc.message());
                if (spec.immutable()) b.immutable(true);
                out.add(b.build());
            }
            for (AddonCode.ExtensionSpec spec : AddonPackage.codeExtensions(name)) {
                ModelDef.Builder b = ModelDef.extendFor(name, spec.inherit());
                if (spec.recName() != null) b.recName(spec.recName());
                for (FieldDef f : spec.fields()) b.field(f);
                for (jodoo.core.meta.Constraint c : spec.constraints())
                    b.constraint(c.fields(), c.method());
                out.add(b.build());
            }
            Map<String, ModelDef.Builder> code = new LinkedHashMap<>();
            for (AddonCode.MethodSpec spec : AddonPackage.codeMethods(name))
                code.computeIfAbsent(spec.model(), m -> ModelDef.extendFor(name, m))
                        .javaMethod(spec.name(), spec.body(), spec.kind());
            for (ModelDef.Builder b : code.values()) out.add(b.build());
            out.addAll(ModelClassCompiler.compile(name, AddonPackage.modelClasses(name)));
        }
        return out;
    }
}
