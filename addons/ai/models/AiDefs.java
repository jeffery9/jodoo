package jodoo.addons.ai.models;

import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;

import java.util.List;

/** Compatibility projection of the JDM model classes for direct registry composition. */
public final class AiDefs {
    public static final String AGENT = "ai.agent";
    public static final String AGENT_SKILL = "ai.agent.skill";
    public static final String PROVIDER = "ai.provider";

    private AiDefs() {}

    public static List<ModelDef> defs() {
        return ModelClassCompiler.compile("ai", AiModels.classes());
    }
}
