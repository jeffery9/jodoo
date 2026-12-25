package jodoo.core.bdd;

import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ViewService;
import jodoo.core.orm.Env;
import jodoo.core.orm.I18nService;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/ir_ui_view_arch.feature. */
public class IrUiViewArchBddTest {

    @Test("Given an ir.ui.view created with arch_db; when I read the view arch and call get_view; then arch and arch_db stay mirrored and arch_prev holds the raw root arch; when I create a view with arch_fs pointing to an addon data XML; then the arch is loaded from that classpath resource; when I create a view with a traversal arch_fs path; then the path is rejected")
    public void archDbArchFsAndArchPrev() throws Exception {
        Fixtures.Runtime r = ir();
        Env env = irEnv(r);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "Partners");
        vals.put("model", "res.partner");
        vals.put("type", "form");
        vals.put("mode", "primary");
        vals.put("arch_db", "<form><field name=\"name\" string=\"Name\"/></form>");
        int id = IrAdmin.validateAndCreate(env, IrDefs.IR_UI_VIEW, vals);
        eq(env.read(IrDefs.IR_UI_VIEW, id, "arch"),
                "<form><field name=\"name\" string=\"Name\"/></form>");
        eq(env.read(IrDefs.IR_UI_VIEW, id, "arch_db"),
                "<form><field name=\"name\" string=\"Name\"/></form>");
        eq(env.read(IrDefs.IR_UI_VIEW, id, "postprocess"), true);
        Map<String, Object> descriptor = ViewService.getView(env, "res.partner", "form", id);
        eq(descriptor.get("arch_prev"), "<form><field name=\"name\" string=\"Name\"/></form>");
        isTrue(String.valueOf(descriptor.get("arch")).contains("string=\"Name\""));

        Map<String, Object> fsVals = new LinkedHashMap<>();
        fsVals.put("name", "FS View");
        fsVals.put("model", "ir.module.module");
        fsVals.put("type", "list");
        fsVals.put("mode", "primary");
        fsVals.put("arch_fs", "web/data/web_views.xml");
        int fsId = IrAdmin.validateAndCreate(env, IrDefs.IR_UI_VIEW, fsVals);
        String loaded = String.valueOf(env.read(IrDefs.IR_UI_VIEW, fsId, "arch_db"));
        isTrue(loaded.startsWith("<list>") && loaded.contains("<field name=\"summary\"/>"), loaded);
        eq(ViewService.archOf(env.store.get(IrDefs.IR_UI_VIEW, fsId)), loaded);

        Map<String, Object> bad = new LinkedHashMap<>(fsVals);
        bad.put("arch_fs", "../web/manifest.toml");
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> IrAdmin.validateAndCreate(env, IrDefs.IR_UI_VIEW, bad))
                .getMessage().contains("invalid arch_fs path"));
    }

    @Test("Given a view with a string label and a French catalog; when I call get_view with lang fr_FR; then the returned arch contains the French label and no ir.translation records are created")
    public void viewArchTranslationUsesCatalog() throws Exception {
        Fixtures.Runtime r = ir();
        Env env = irEnv(r);
        int id = irView(env, "Partners", "res.partner", "form",
                "<form><field name=\"name\" string=\"Name\" help=\"Full name\"/></form>");
        I18nService.loadLang(env, "fr_FR",
                "{\"code|_|Name\":\"Nom\",\"code|_|Full name\":\"Nom complet\"}");
        Map<String, Object> descriptor = ViewService.getView(env, "res.partner", "form",
                id, "fr_FR", true);
        String arch = String.valueOf(descriptor.get("arch"));
        isTrue(arch.contains("string=\"Nom\"") && arch.contains("help=\"Nom complet\""), arch);
        isNull(env.reg.model("ir.translation"));
    }

    @Test("Given a view with a groups-restricted field and two users; when I call get_view for the denied user with postprocess enabled; then the restricted field is absent from the returned arch; when I call get_view with postprocess disabled or as superuser; then the restricted field is present")
    public void postprocessFiltersGroupsForNonSuperuser() throws Exception {
        Fixtures.Runtime r = res();
        Env env = r.env();
        int company = resCompany(env, "Acme", resCurrency(env, "USD", "$"));
        int group = resGroup(env, "Sales User", null);
        GroupService.sync(env);
        int allowed = BddSupport.resUser(env, "alice", "Alice", company, List.of(group));
        int denied = BddSupport.resUser(env, "bob", "Bob", company, List.of());
        int restrictedGroup = resGroup(env, "Restricted", null);
        XmlIds.register(env, "base", "group_restricted", ResDefs.RES_GROUPS, restrictedGroup, true);
        int id = irView(env, "Secret", "res.partner", "form",
                "<form><field name=\"name\"/>"
                + "<field name=\"email\" groups=\"base.group_restricted\"/></form>");

        Env deniedEnv = env.withUser(denied);
        String filtered = String.valueOf(ViewService.getView(deniedEnv, "res.partner", "form",
                id, "en_US", true).get("arch"));
        isFalse(filtered.contains("name=\"email\""), filtered);
        isTrue(filtered.contains("name=\"name\""), filtered);

        String unfiltered = String.valueOf(ViewService.getView(deniedEnv, "res.partner", "form",
                id, "en_US", false).get("arch"));
        isTrue(unfiltered.contains("name=\"email\""), unfiltered);

        String suArch = String.valueOf(ViewService.getView(env, "res.partner", "form",
                id, "en_US", true).get("arch"));
        isTrue(suArch.contains("name=\"email\""), suArch);

        String allowedArch = String.valueOf(ViewService.getView(env.withUser(allowed),
                "res.partner", "form", id, "en_US", true).get("arch"));
        isTrue(allowedArch.contains("name=\"email\""), allowedArch);
    }
}
