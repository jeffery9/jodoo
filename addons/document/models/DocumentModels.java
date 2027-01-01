package jodoo.addons.document.models;

import jodoo.core.module.AddonCode;
import jodoo.core.orm.Record;

import java.util.List;

/** Compiled Java entry point for the {@code document} addon; models are JDM model classes. */
public final class DocumentModels implements AddonCode {
    @Override
    public String addon() { return "document"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return classes();
    }

    public static List<Class<? extends Record<?>>> classes() {
        return List.of(Document.class, DocumentVersion.class, DocumentShare.class,
                DocumentAccess.class, DocumentReview.class, DocumentDistribution.class,
                DocumentAudit.class, DocumentAttachment.class);
    }

    static int firstId(List<Integer> ids) {
        return ids == null || ids.isEmpty() ? 0 : ids.get(0);
    }

    static String strArg(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }
}
