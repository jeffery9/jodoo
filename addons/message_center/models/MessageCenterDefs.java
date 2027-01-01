package jodoo.addons.message_center.models;

import jodoo.addons.mail.models.MailDefs;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;

import java.util.List;

/** Compatibility projection of the JDM model classes for direct registry composition. */
public final class MessageCenterDefs {
    public static final String MESSAGE = MailDefs.INBOUND;
    public static final String ACCESS = "mail.inbound.message.access";

    private MessageCenterDefs() {}

    /** In-place extension fields added to {@code mail.inbound.message}. */
    public static List<FieldDef> extensionFields() {
        return List.copyOf(messageExtension().fields);
    }

    /** Standalone extension model for direct registry composition in tests. */
    public static ModelDef messageExtension() {
        return ModelClassCompiler.compile("message_center", List.of(MessageInboundExtension.class)).get(0);
    }

    public static List<ModelDef> defs() {
        return ModelClassCompiler.compile("message_center", List.of(MessageAccess.class));
    }
}
