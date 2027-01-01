package jodoo.addons.project.models;

import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;

import java.util.List;

/** Compatibility projection of the JDM {@code project} model classes onto ModelDef contributions. */
public final class ProjectDefs {
    public static final String SERVICE = "project.service";
    public static final String RESOURCE = "project.resource";
    public static final String PROJECT = "project.project";
    public static final String TASK = "project.task";
    public static final String ASSIGNMENT = "project.assignment";

    private ProjectDefs() {}

    public static List<ModelDef> defs() {
        return ModelClassCompiler.compile("project", ProjectModels.classes());
    }
}
