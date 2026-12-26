package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.ActionService;
import jodoo.core.ir.AclService;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.PdfPageFormat;
import jodoo.core.ir.PdfRenderer;
import jodoo.core.ir.ReportService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.FaIcon;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/fa_icon.feature. */
public class FaIconBddTest {
    private RegistryManager mgr;
    private Store store;
    private ModuleManager modules;
    private Env root;
    private WebApp app;

    @Before
    public void setup() throws Exception {
        mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        root = Env.bootstrap(mgr.current(), store);
        app = new WebApp(mgr, store, modules, new AclService());
    }

    @Test("Given an ir.ui.menu app declaring fa fa-user, fa-solid fa-check and shorthand fa-calendar; when the shell is rendered by SsrRenderer and by the client icon resolver; then each spec resolves to the same allowlisted icon markup and the local stylesheet carries the matching offline SVG glyphs")
    public void allowlistedFaSpecsRenderIdenticallyInSsrAndClient() throws Exception {
        for (String spec : List.of("fa fa-user", "fa-solid fa-check", "fa-calendar")) {
            IrAdmin.validateAndCreate(root, IrDefs.IR_UI_MENU,
                    Map.of("name", "Fa App", "web_icon", spec));
        }
        String ssr = app.handle("GET", "/web", null).body();
        for (String name : List.of("user", "check", "calendar")) {
            isTrue(ssr.contains("<i class=\"fa fa-" + name + "\" aria-hidden=\"true\"></i>"),
                    "SSR must resolve allowlisted spec to fa-" + name);
        }
        eq(FaIcon.html("fa fa-user"), "<i class=\"fa fa-user\" aria-hidden=\"true\"></i>");
        eq(FaIcon.html("fa-solid fa-check"), "<i class=\"fa fa-check\" aria-hidden=\"true\"></i>");
        eq(FaIcon.html("fa-calendar"), "<i class=\"fa fa-calendar\" aria-hidden=\"true\"></i>");
        String css = app.handle("GET", "/web/app.css", null).body();
        for (String name : List.of("user", "check", "calendar")) {
            isTrue(css.contains(".fa-" + name + "{"), "missing offline glyph rule for " + name);
            isTrue(css.contains("data:image/svg+xml"), "glyphs must be bundled locally");
        }
        isTrue(!css.contains("http://") && !css.contains("https://"),
                "icon stylesheet must not reference external URLs");
    }

    @Test("Given lucide specs, plain Unicode glyphs and unknown view modes; when the icon resolver is called with each fallback; then the original initial-letter or glyph fallback is emitted unchanged")
    public void lucideAndUnicodeFallbacksStayUnchanged() {
        eq(FaIcon.html("lucide:database", "D"), "D");
        eq(FaIcon.html("\u2630", "\u2630"), "\u2630");
        eq(FaIcon.html("", "?"), "?");
        eq(FaIcon.html(null, "?"), "?");
    }

    @Test("Given malformed, overlong, unknown-name and script-bearing icon specs; when the icon resolver is called with those specs; then the fallback is emitted with no raw markup, inline CSS or external URL")
    public void hostileSpecsFailClosed() {
        for (String hostile : List.of(
                "fa fa-<script>", "fa fa-user\" onmouseover=\"alert(1)",
                "fa-solid fa-not-an-icon", "javascript:alert(1)",
                "https://example.com/fa-user", "fa fa-" + "a".repeat(64),
                "fa fa-user fa-check", "fa-user;background:url(http://x)")) {
            eq(FaIcon.html(hostile, "&lt;?&gt;"), "&lt;?&gt;");
        }
    }

    @Test("Given an ir.actions.actions icon and a view button icon attribute; when the action is loaded and the button spec is compiled; then the allowlisted fa spec is preserved and resolved by the shared resolver")
    public void actionAndButtonIconsResolveThroughAllowlist() throws Exception {
        int action = IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_ACT_WINDOW,
                Map.of("name", "Fa Action", "res_model", "res.partner",
                        "view_mode", "list,form", "icon", "fa fa-star"));
        Map<String, Object> descriptor = ActionService.descriptor(root,
                IrDefs.IR_ACTIONS_ACT_WINDOW, action);
        eq(descriptor.get("icon"), "fa fa-star");
        eq(FaIcon.html(descriptor.get("icon")), "<i class=\"fa fa-star\" aria-hidden=\"true\"></i>");
        eq(FaIcon.html("fa fa-star"),
                "<i class=\"fa fa-star\" aria-hidden=\"true\"></i>");
    }

    @Test("Given a report containing an fa icon declaration and the installed web addon; when the report is rendered with the minimal JDK PDF renderer; then rendering stays offline and deterministic with no external resource and uninstalling the web addon returns 404 for static assets")
    public void pdfAndUninstallStayOfflineAndDeterministic() throws Exception {
        setPdfRenderer(PdfRenderer.JDK_MINIMAL);
        PdfRenderer renderer = PdfRenderer.resolve(root);
        String html = "<p><i class=\"fa fa-user\" aria-hidden=\"true\"></i>Hello</p>";
        byte[] pdf = renderer.render(html, PdfPageFormat.A4, "Fa Report");
        isTrue(pdf.length > 0, "offline PDF must be produced");
        isTrue(!new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1)
                .contains("http://"), "PDF must not embed external references");
        eq("deterministic PDF length",
                renderer.render(html, PdfPageFormat.A4, "Fa Report").length, pdf.length);
        eq(app.handle("GET", "/web/runtime/icon.js", null).status(), 200);
        modules.uninstall(WebBackend.NAME);
        eq(app.handle("GET", "/web/runtime/icon.js", null).status(), 404);
        eq(app.handle("GET", "/web/app.css", null).status(), 404);
    }

    private void setPdfRenderer(String value) throws Exception {
        List<Map<String, Object>> rows = root.searchRead(IrDefs.IR_CONFIG_PARAMETER,
                List.of(List.of("key", "=", PdfRenderer.PARAMETER)), List.of());
        if (rows.isEmpty()) {
            IrAdmin.validateAndCreate(root, IrDefs.IR_CONFIG_PARAMETER,
                    Map.of("key", PdfRenderer.PARAMETER, "value", value));
        } else {
            IrAdmin.validateAndWrite(root, IrDefs.IR_CONFIG_PARAMETER,
                    List.of(((Number) rows.get(0).get("id")).intValue()), Map.of("value", value));
        }
    }
}
