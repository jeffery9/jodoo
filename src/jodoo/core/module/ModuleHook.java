package jodoo.core.module;

import jodoo.core.orm.Env;

/**
 * Odoo-style module lifecycle hooks: pre_init_hook, post_init_hook and
 * uninstall_hook, expressed as pure-JDK Java callbacks rather than Python
 * functions. Every hook receives a bootstrap {@link Env} pinned to the
 * generation published at that point in the lifecycle.
 */
public interface ModuleHook {
    /** Runs before the new Registry generation is published on install. */
    default void preInit(Env env) {}

    /** Runs after data files are loaded on install or upgrade. */
    default void postInit(Env env) {}

    /** Runs before data cleanup and Registry withdrawal on uninstall. */
    default void uninstall(Env env) {}
}
