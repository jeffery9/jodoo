package jodoo.core.ir;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.ArrayList;
import java.util.List;

/**
 * Declarative Odoo module catalog metadata: ir.module.category, ir.module.module,
 * ir.module.module.dependency and ir.module.module.exclusion. Opt-in together
 * with {@link IrDefs} via {@code jodoo.core.http.RegistryPresets.withIrModels}.
 */
public final class IrModuleDefs {
    public static final String IR_MODULE_CATEGORY = "ir.module.category";
    public static final String IR_MODULE_MODULE = "ir.module.module";
    public static final String IR_MODULE_MODULE_DEPENDENCY = "ir.module.module.dependency";
    public static final String IR_MODULE_MODULE_EXCLUSION = "ir.module.module.exclusion";

    /** Odoo 19 ir.module.module STATES. */
    public static final List<String> STATES = List.of(
            "uninstallable", "uninstalled", "installed",
            "to upgrade", "to remove", "to install");
    /** Odoo 19 dependency/exclusion states: STATES plus unknown. */
    public static final List<String> DEP_STATES = append(STATES, "unknown");
    public static final List<String> LICENSES = List.of(
            "GPL-2", "GPL-2 or any later version", "GPL-3", "GPL-3 or any later version",
            "AGPL-3", "LGPL-3", "Other OSI approved licence", "OEEL-1", "OPL-1",
            "Other proprietary");

    private IrModuleDefs() {}

    public static List<String> names() {
        return List.of(IR_MODULE_CATEGORY, IR_MODULE_MODULE,
                IR_MODULE_MODULE_DEPENDENCY, IR_MODULE_MODULE_EXCLUSION);
    }

    public static boolean isIrModuleModel(String name) {
        return name != null && names().contains(name);
    }

    public static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>();
        out.add(category());
        out.add(module());
        out.add(dependency());
        out.add(exclusion());
        return out;
    }

    private static ModelDef category() {
        return ModelDef.define("base", IR_MODULE_CATEGORY)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE)
                        .comodel(IR_MODULE_CATEGORY).ondelete("restrict").build())
                .field(FieldDef.of("child_ids", FieldType.ONE2MANY)
                        .comodel(IR_MODULE_CATEGORY).inverse("parent_id").ondelete("restrict").build())
                .field(FieldDef.of("module_ids", FieldType.ONE2MANY)
                        .comodel(IR_MODULE_MODULE).inverse("category_id").build())
                .field(FieldDef.of("description", FieldType.TEXT).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).build())
                .field(FieldDef.of("visible", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("exclusive", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("xml_id", FieldType.CHAR).build())
                .method("_check_parent_not_circular", (c, a) -> {
                    for (int id : c.ids) IrModuleService.checkCategoryParent(Env.of(c.env), id);
                    return true;
                })
                .constraint(List.of("parent_id"), "_check_parent_not_circular")
                .build();
    }

    private static ModelDef module() {
        return ModelDef.define("base", IR_MODULE_MODULE)
                .recName("shortdesc")
                .recNamesSearch("name", "shortdesc", "summary")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("category_id", FieldType.MANY2ONE)
                        .comodel(IR_MODULE_CATEGORY).ondelete("set_null").build())
                .field(FieldDef.of("shortdesc", FieldType.CHAR).build())
                .field(FieldDef.of("summary", FieldType.CHAR).build())
                .field(FieldDef.of("description", FieldType.TEXT).build())
                .field(FieldDef.of("author", FieldType.CHAR).build())
                .field(FieldDef.of("maintainer", FieldType.CHAR).build())
                .field(FieldDef.of("contributors", FieldType.TEXT).build())
                .field(FieldDef.of("website", FieldType.CHAR).build())
                .field(FieldDef.of("installed_version", FieldType.CHAR).build())
                .field(FieldDef.of("latest_version", FieldType.CHAR).build())
                .field(FieldDef.of("published_version", FieldType.CHAR).build())
                .field(FieldDef.of("url", FieldType.CHAR).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(100).build())
                .field(FieldDef.of("dependencies_id", FieldType.ONE2MANY)
                        .comodel(IR_MODULE_MODULE_DEPENDENCY).inverse("module_id").build())
                .field(FieldDef.of("exclusion_ids", FieldType.ONE2MANY)
                        .comodel(IR_MODULE_MODULE_EXCLUSION).inverse("module_id").build())
                .field(FieldDef.of("auto_install", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection(STATES.toArray(String[]::new))
                        .defaultValue("uninstallable").build())
                .field(FieldDef.of("demo", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("license", FieldType.SELECTION)
                        .selection(LICENSES.toArray(String[]::new)).defaultValue("AGPL-3").build())
                .field(FieldDef.of("application", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("icon", FieldType.CHAR)
                        .defaultValue(MenuService.DEFAULT_ICON_PATH).build())
                .field(FieldDef.of("to_buy", FieldType.BOOLEAN).defaultValue(false).build())
                .method("_check_name_uniq", (c, a) -> {
                    for (int id : c.ids) IrModuleService.checkModuleNameUnique(Env.of(c.env), id);
                    return true;
                })
                .constraint(List.of("name"), "_check_name_uniq")
                .build();
    }

    private static ModelDef dependency() {
        return link(IR_MODULE_MODULE_DEPENDENCY, "depend_id");
    }

    private static ModelDef exclusion() {
        return link(IR_MODULE_MODULE_EXCLUSION, "exclusion_id");
    }

    private static ModelDef link(String name, String targetField) {
        return ModelDef.define("base", name)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("module_id", FieldType.MANY2ONE)
                        .comodel(IR_MODULE_MODULE).required(true).ondelete("cascade").build())
                .field(FieldDef.of(targetField, FieldType.MANY2ONE)
                        .comodel(IR_MODULE_MODULE).ondelete("set_null").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection(DEP_STATES.toArray(String[]::new)).defaultValue("unknown").build())
                .field(FieldDef.of("auto_install_required", FieldType.BOOLEAN).defaultValue(true).build())
                .method("_check_unique", (c, a) -> {
                    for (int id : c.ids) IrModuleService.checkLinkUnique(Env.of(c.env), c.model.name, id);
                    return true;
                })
                .constraint(List.of("module_id", "name"), "_check_unique")
                .build();
    }

    private static List<String> append(List<String> base, String extra) {
        List<String> out = new ArrayList<>(base);
        out.add(extra);
        return List.copyOf(out);
    }
}
