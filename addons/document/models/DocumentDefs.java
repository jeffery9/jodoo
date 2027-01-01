package jodoo.addons.document.models;

import jodoo.addons.hr.models.HrDefs;
import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;

import java.util.List;

/** Compatibility projection of the JDM model classes for direct registry composition. */
public final class DocumentDefs {
    public static final String DOCUMENT = "document.document";
    public static final String VERSION = "document.version";
    public static final String SHARE = "document.share";
    public static final String ORG_UNIT = HrDefs.ORG_UNIT;
    public static final String ACCESS = "document.access";
    public static final String REVIEW = "document.review";
    public static final String DISTRIBUTION = "document.distribution";
    public static final String AUDIT = "document.audit";
    public static final String ATTACHMENT = "document.attachment";

    private DocumentDefs() {}

    public static List<ModelDef> defs() {
        return ModelClassCompiler.compile("document", DocumentModels.classes());
    }
}
