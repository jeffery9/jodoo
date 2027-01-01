package jodoo.addons.hr.models;

import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;

import java.util.List;

/** Compatibility projection of the JDM {@code hr} model classes onto ModelDef contributions. */
public final class HrDefs {
    public static final String ORG_UNIT = "hr.org.unit";
    public static final String EMPLOYEE = "hr.employee";
    public static final String ASSIGNMENT = "hr.org.assignment";

    private HrDefs() {}

    public static List<ModelDef> defs() {
        return ModelClassCompiler.compile("hr", HrModels.classes());
    }
}
