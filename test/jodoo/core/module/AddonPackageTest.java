package jodoo.core.module;

import jodoo.core.module.ModuleManifest.DataRow;
import jodoo.core.module.ModuleManifest.XmlRef;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Unit-level verification of the classpath addon package loader. */
public class AddonPackageTest {

    @Test("The addon loader discovers the todo package and reads its manifest and assets")
    public void discoverAndManifest() {
        isTrue(AddonPackage.discover().contains("todo"));
        isTrue(AddonPackage.exists("todo"));
        isTrue(AddonPackage.exists("todo", "static/src/js/todo_board.js"));
        isTrue(!AddonPackage.exists("todo", "static/src/js/missing.js"));
        ModuleManifest m = AddonPackage.manifest("todo");
        m.validate();
        eq(m.name, "todo");
        eq(m.depends, List.of("web"));
        eq(m.models.size(), 0);
        eq(AddonPackage.codeModels("todo").size(), 2);
        eq(AddonPackage.controllers("todo").size(), 11);
        isTrue(!AddonPackage.exists("todo", "models/todo.json"));
        isTrue(!AddonPackage.exists("todo", "controllers/todo.json"));
        List<AddonPackage.Asset> assets = AddonPackage.assets("todo");
        eq(assets.size(), 4);
        eq(assets.get(0).kind(), "css");
        eq(assets.get(1).kind(), "scss");
        eq(assets.get(2).kind(), "js");
        eq(assets.get(3).kind(), "xml");
        isTrue(AddonPackage.assets("unknown").isEmpty());
    }

    @Test("XML data parsing resolves ref attributes and rejects unsafe paths")
    public void xmlDataAndPathGuards() {
        List<DataRow> rows = AddonPackage.parseXmlData("/addons/todo/", "views/todo_views.xml", "todo");
        isTrue(rows.size() >= 10);
        DataRow boardMenu = rows.stream().filter(r -> "menu_todo_board".equals(r.xmlId()))
                .findFirst().orElse(null);
        notNull(boardMenu);
        eq(boardMenu.values().get("parent_id"), new XmlRef("todo.menu_todo"));
        eq(boardMenu.values().get("action"), new XmlRef("todo.action_todo_board"));
        for (String bad : List.of("../manifest.toml", "/addons/todo/manifest.toml",
                "static/../manifest.toml", "static\\todo_board.js")) {
            try {
                AddonPackage.text("todo", bad);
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
                "# comment\nname = \"todo\"\nauto_install = true\ndepends = [\"web\", \"base\"]\n");
        eq(kv.get("name"), "todo");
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
