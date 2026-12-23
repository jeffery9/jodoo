package jodoo.core.module;

import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.ModelDef;
import jodoo.core.Registry;
import jodoo.core.RegistryManager;
import jodoo.core.Store;
import jodoo.core.module.ModuleManifest.DataRow;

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

        Registry previous = manager.current();
        List<ModelDef> previousDefs = defsFor(installOrder);
        List<String> nextOrder = new ArrayList<>(installOrder);
        nextOrder.addAll(fresh);
        Registry next;
        try {
            next = manager.setModuleDefs(defsFor(nextOrder));
        } catch (RuntimeException e) {
            manager.rollback(previous, previousDefs);
            throw e;
        }
        Map<String, List<DataRef>> created = new LinkedHashMap<>();
        try {
            Env env = Env.bootstrap(next, store);
            for (String name : fresh) {
                List<DataRef> refs = new ArrayList<>();
                for (DataRow row : catalog.get(name).data) {
                    int id = env.create(row.model(), row.values());
                    refs.add(new DataRef(row.model(), id));
                    if (row.xmlId() != null) {
                        XmlIds.Ref xid = XmlIds.register(env, name + "." + row.xmlId(),
                                row.model(), id, row.noupdate());
                        refs.add(new DataRef(XmlIds.MODEL, xid.rowId()));
                    }
                }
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
        notifyChange();
        return fresh;
    }

    /** Alias of install for Odoo's "install / enable" workflow. */
    public synchronized List<String> enable(String... names) { return install(names); }

    /** Installs all modules marked auto_install (plus their dependencies). */
    public synchronized List<String> installAuto() {
        List<String> auto = new ArrayList<>();
        for (ModuleManifest m : catalog.values())
            if (m.autoInstall && !installed.contains(m.name)) auto.add(m.name);
        return install(auto);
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
        List<String> nextOrder = new ArrayList<>(installOrder);
        nextOrder.remove(name);
        Registry next;
        try {
            next = manager.setModuleDefs(defsFor(nextOrder));
        } catch (RuntimeException e) {
            manager.rollback(previous, previousDefs);
            throw e;
        }
        List<DataRef> refs = installedData.remove(name);
        if (refs != null)
            for (int i = refs.size() - 1; i >= 0; i--)
                store.delete(refs.get(i).model(), refs.get(i).id());
        installOrder = nextOrder;
        installed.remove(name);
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
            Registry next = manager.setModuleDefs(defsFor(installOrder));
            Env env = Env.bootstrap(next, store);
            for (DataRow row : catalog.get(name).data) {
                if (row.xmlId() == null) continue;
                String complete = name + "." + row.xmlId();
                XmlIds.Ref existing = XmlIds.find(env, complete);
                if (existing != null && existing.noupdate()) continue;
                if (existing != null) {
                    env.write(existing.model(), List.of(existing.resId()), row.values());
                } else {
                    int id = env.create(row.model(), row.values());
                    XmlIds.Ref xid = XmlIds.register(env, complete, row.model(), id, row.noupdate());
                    created.add(new DataRef(row.model(), id));
                    created.add(new DataRef(XmlIds.MODEL, xid.rowId()));
                }
            }
            if (!created.isEmpty())
                installedData.computeIfAbsent(name, k -> new ArrayList<>()).addAll(created);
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

    private List<ModelDef> defsFor(List<String> order) {
        List<ModelDef> out = new ArrayList<>();
        for (String name : order) out.addAll(catalog.get(name).models);
        return out;
    }
}
