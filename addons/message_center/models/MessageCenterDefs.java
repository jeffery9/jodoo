package jodoo.addons.message_center.models;

import jodoo.addons.hr.models.HrDefs;
import jodoo.addons.mail.models.MailDefs;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/** Model declarations for the inbound message management center addon. */
public final class MessageCenterDefs {
    public static final String MESSAGE = MailDefs.INBOUND;
    public static final String ACCESS = "mail.inbound.message.access";

    private MessageCenterDefs() {}

    /** In-place extension fields added to {@code mail.inbound.message}. */
    public static List<FieldDef> extensionFields() {
        return List.of(
                FieldDef.of("owner_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("set_null").build(),
                FieldDef.of("assigned_unit_id", FieldType.MANY2ONE)
                        .comodel(HrDefs.ORG_UNIT).ondelete("set_null").build(),
                FieldDef.of("access_scope", FieldType.SELECTION)
                        .selection("public", "unit", "restricted", "private")
                        .required(true).defaultValue("private").build());
    }

    /** Standalone extension model for direct registry composition in tests. */
    public static ModelDef messageExtension() {
        ModelDef.Builder builder = ModelDef.extendFor("message_center", MESSAGE);
        for (FieldDef field : extensionFields()) builder.field(field);
        return builder.build();
    }

    public static List<ModelDef> defs() {
        return List.of(access());
    }

    private static ModelDef access() {
        return ModelDef.define("message_center", ACCESS)
                .recName("level")
                .field(FieldDef.of("message_id", FieldType.MANY2ONE)
                        .comodel(MESSAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("unit_id", FieldType.MANY2ONE)
                        .comodel(HrDefs.ORG_UNIT).ondelete("cascade").build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("cascade").build())
                .field(FieldDef.of("level", FieldType.SELECTION)
                        .selection("read", "manage").required(true).defaultValue("read").build())
                .build();
    }
}
