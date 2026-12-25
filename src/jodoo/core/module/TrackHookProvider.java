package jodoo.core.module;

import jodoo.core.meta.TrackHook;

/**
 * Optional addon contribution of a generation-scoped {@link TrackHook}.
 * Implemented by addon code classes to wire automatic field-change tracking
 * when the addon is installed and withdraw it on uninstall.
 */
public interface TrackHookProvider extends ModuleHook {
    /** Returns the hook to install, or {@code null} when the addon has none. */
    TrackHook trackHook();
}
