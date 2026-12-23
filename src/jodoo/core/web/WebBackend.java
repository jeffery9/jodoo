package jodoo.core.web;

import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleManifest;

import java.util.List;

/**
 * Backend-side bridge to the Odoo-style {@code web} addon under {@code addons/web/}.
 *
 * <p>The web addon owns its manifest, launcher XML data and browser assets;
 * {@link AddonPackage} resolves them from the classpath. This class only holds
 * the contract identifiers and bootstrap helpers consumed by the backend web
 * layer ({@link WebApp} and {@link WebClientProtocol}).</p>
 */
public final class WebBackend {
    public static final String NAME = "web";
    public static final String MENU_WEB = "menu_web";
    public static final String ACTION_APPS = "action_apps";
    public static final String VIEW_MODULE_LIST = "view_module_list";
    public static final String XMLID_MENU = NAME + "." + MENU_WEB;
    public static final String XMLID_ACTION = NAME + "." + ACTION_APPS;
    public static final String XMLID_VIEW = NAME + "." + VIEW_MODULE_LIST;

    private static final String HTML = "static/index.html";
    private static final String CSS = "static/app.css";
    private static final String JS = "static/app.js";

    private WebBackend() {}

    /** Returns the declarative manifest read from the web addon package. */
    public static ModuleManifest manifest() {
        return AddonPackage.manifest(NAME);
    }

    /** Reads the browser shell and assets from the web addon package. */
    public static String html() { return AddonPackage.text(NAME, HTML); }
    public static String css() { return AddonPackage.text(NAME, CSS); }
    public static String js() { return AddonPackage.text(NAME, JS); }

    /** Registers the web addon if absent, then lets the module system install auto_install modules. */
    public static List<String> installAuto(ModuleManager modules) {
        try {
            modules.manifest(NAME);
        } catch (IllegalArgumentException notRegistered) {
            modules.register(manifest());
        }
        return modules.installAuto();
    }
}
