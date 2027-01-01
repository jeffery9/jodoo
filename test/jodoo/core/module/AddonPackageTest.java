package jodoo.core.module;

import jodoo.core.module.ModuleManifest.DataRow;
import jodoo.core.module.ModuleManifest.XmlRef;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Unit-level verification of the classpath addon package loader. */
public class AddonPackageTest {

    @Test("The addon loader discovers the project package and reads its manifest and assets")
    public void discoverAndManifest() {
        isTrue(AddonPackage.discover().contains("project"));
        isTrue(AddonPackage.exists("project"));
        isTrue(AddonPackage.exists("project", "static/src/js/project_board.js"));
        isTrue(!AddonPackage.exists("project", "static/src/js/missing.js"));
        ModuleManifest m = AddonPackage.manifest("project");
        m.validate();
        eq(m.name, "project");
        eq(m.depends, List.of("web"));
        eq(m.models.size(), 0);
        eq(AddonPackage.modelClasses("project").size(), 8);
        eq(AddonPackage.controllers("project").size(), 27);
        isTrue(!AddonPackage.exists("project", "models/project.json"));
        isTrue(!AddonPackage.exists("project", "controllers/project.json"));
        List<AddonPackage.Asset> assets = AddonPackage.assets("project");
        eq(assets.size(), 5);
        eq(assets.get(0).kind(), "css");
        eq(assets.get(1).kind(), "scss");
        eq(assets.get(2).kind(), "js");
        eq(assets.get(3).kind(), "js");
        eq(assets.get(4).kind(), "xml");
        isTrue(assets.stream().allMatch(a -> "web.assets_backend".equals(a.bundle())
                && "append".equals(a.directive()) && a.target().isEmpty()),
                "plain paths are append directives of their bundle");
        isTrue(AddonPackage.assets("unknown").isEmpty());
    }

    @Test("An [assets] table keeps bundle order, multiline arrays and inline-table directives")
    public void assetsTableParsing() {
        Map<String, String> kv = AddonPackage.parseToml("""
                name = "demo"
                [assets]
                "web.assets_backend" = [
                    "static/src/a.js", # ordered path
                    { directive = "before", path = "static/src/b.js", target = "static/src/a.js" },
                ]
                "web.assets_common" = ["static/app.js"]
                """);
        eq(kv.get("name"), "demo");
        String list = kv.get("assets.\"web.assets_backend\"");
        isTrue(list.contains("static/src/a.js"), "multiline arrays keep their paths");
        isTrue(list.contains("directive = \"before\"") && list.contains("target = \"static/src/a.js\""),
                "inline-table directives survive comments and line breaks");
        isTrue(!list.contains("# ordered path"), "comments inside arrays are stripped");
        eq(kv.get("assets.\"web.assets_common\""), "[\"static/app.js\"]");
        isTrue(AddonPackage.assets("web").stream().anyMatch(a -> "include".equals(a.directive())
                        && "web.assets_common".equals(a.path()) && a.kind().isEmpty()),
                "include is a directive, not a kind");
    }

    @Test("XML data parsing resolves ref attributes and rejects unsafe paths")
    public void xmlDataAndPathGuards() {
        List<DataRow> rows = AddonPackage.parseXmlData("/addons/project/", "views/project_views.xml", "project");
        isTrue(rows.size() >= 10);
        DataRow boardMenu = rows.stream().filter(r -> "menu_project_board".equals(r.xmlId()))
                .findFirst().orElse(null);
        notNull(boardMenu);
        eq(boardMenu.values().get("parent_id"), new XmlRef("project.menu_project"));
        eq(boardMenu.values().get("action"), new XmlRef("project.action_project_board"));
        for (String bad : List.of("../manifest.toml", "/addons/project/manifest.toml",
                "static/../manifest.toml", "static\\project_board.js")) {
            try {
                AddonPackage.text("project", bad);
                isTrue(false, "expected path rejection: " + bad);
            } catch (IllegalArgumentException expected) {
                isTrue(true);
            }
        }
        try {
            AddonPackage.text("../etc", "manifest.toml");
            isTrue(false, "expected addon name rejection");
        } catch (IllegalArgumentException expected) {
            isTrue(true);
        }
    }

    @Test("Flat TOML parsing and XmlRef validation handle lists and blank references")
    public void tomlAndXmlRef() {
        Map<String, String> kv = AddonPackage.parseToml(
                "# comment\nname = \"project\"\nauto_install = true\ndepends = [\"web\", \"base\"]\n");
        eq(kv.get("name"), "project");
        eq(kv.get("auto_install"), "true");
        eq(AddonPackage.parseList(kv.get("depends")), List.of("web", "base"));
        try {
            new XmlRef("  ");
            isTrue(false, "expected blank XmlRef rejection");
        } catch (IllegalArgumentException expected) {
            isTrue(true);
        }
    }
}
