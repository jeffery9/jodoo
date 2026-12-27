package jodoo.addons.document.models;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;

import java.util.List;

/**
 * Odoo-style {@code document} addon backend: documents, immutable content
 * versions and share links. All writes go through the caller's {@link Env}.
 */
public final class DocumentDefs {
    public static final String DOCUMENT = "document.document";
    public static final String VERSION = "document.version";
    public static final String SHARE = "document.share";

    private DocumentDefs() {}

    public static List<ModelDef> defs() {
        return List.of(document(), version(), share());
    }

    private static Object arg(Object[] args, int index) {
        return args != null && args.length > index ? args[index] : null;
    }

    private static ModelDef document() {
        return ModelDef.define("document", DOCUMENT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("description", FieldType.TEXT).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("draft", "active", "archived")
                        .required(true).defaultValue("draft").build())
                .field(FieldDef.of("res_model", FieldType.CHAR).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).build())
                .field(FieldDef.of("version_no", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("checksum", FieldType.CHAR).readonly(true).build())
                .field(FieldDef.of("file_size", FieldType.INTEGER).readonly(true).build())
                .field(FieldDef.of("mimetype", FieldType.CHAR).readonly(true).build())
                .method("add_version", (c, a) -> DocumentService.addVersion(Env.of(c.env), c.ids,
                        arg(a, 0), arg(a, 1), arg(a, 2)))
                .method("action_activate", (c, a) -> DocumentService.transition(
                        Env.of(c.env), c.ids, "active"))
                .method("action_archive", (c, a) -> DocumentService.transition(
                        Env.of(c.env), c.ids, "archived"))
                .method("create_share", (c, a) -> DocumentService.createShare(
                        Env.of(c.env), c.ids, arg(a, 0)))
                .build();
    }

    private static ModelDef version() {
        return ModelDef.define("document", VERSION)
                .recName("name")
                .field(FieldDef.of("document_id", FieldType.MANY2ONE)
                        .comodel(DOCUMENT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("version_no", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("note", FieldType.TEXT).build())
                .field(FieldDef.of("datas", FieldType.BINARY).build())
                .field(FieldDef.of("checksum", FieldType.CHAR).readonly(true).build())
                .field(FieldDef.of("file_size", FieldType.INTEGER).readonly(true).build())
                .field(FieldDef.of("mimetype", FieldType.CHAR).readonly(true).build())
                .build();
    }

    private static ModelDef share() {
        return ModelDef.define("document", SHARE)
                .recName("token")
                .field(FieldDef.of("document_id", FieldType.MANY2ONE)
                        .comodel(DOCUMENT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("token", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("expires_on", FieldType.CHAR).build())
                .field(FieldDef.of("revoked", FieldType.BOOLEAN).defaultValue(false).build())
                .method("action_revoke", (c, a) -> DocumentService.revokeShare(
                        Env.of(c.env), c.ids))
                .build();
    }
}
