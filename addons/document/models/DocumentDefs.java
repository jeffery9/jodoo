package jodoo.addons.document.models;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;

import java.util.List;

/**
 * Odoo-style {@code document} addon backend: documents, immutable content
 * versions, share links, organization units, access scopes, official document
 * review/distribution workflow, audit trail and attachment links. All writes
 * go through the caller's {@link Env}.
 */
public final class DocumentDefs {
    public static final String DOCUMENT = "document.document";
    public static final String VERSION = "document.version";
    public static final String SHARE = "document.share";
    public static final String ORG_UNIT = "document.org.unit";
    public static final String ORG_MEMBER = "document.org.member";
    public static final String ACCESS = "document.access";
    public static final String REVIEW = "document.review";
    public static final String DISTRIBUTION = "document.distribution";
    public static final String AUDIT = "document.audit";
    public static final String ATTACHMENT = "document.attachment";

    private DocumentDefs() {}

    public static List<ModelDef> defs() {
        return List.of(document(), version(), share(), orgUnit(), orgMember(),
                access(), review(), distribution(), audit(), attachment());
    }

    private static Object arg(Object[] args, int index) {
        return args != null && args.length > index ? args[index] : null;
    }

    private static int firstId(List<Integer> ids) {
        return ids == null || ids.isEmpty() ? 0 : ids.get(0);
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
                .field(FieldDef.of("doc_type", FieldType.SELECTION)
                        .selection("general", "official")
                        .required(true).defaultValue("general").build())
                .field(FieldDef.of("doc_number", FieldType.CHAR).build())
                .field(FieldDef.of("security_level", FieldType.SELECTION)
                        .selection("public", "internal", "secret", "confidential")
                        .defaultValue("internal").build())
                .field(FieldDef.of("urgency", FieldType.SELECTION)
                        .selection("normal", "urgent", "express")
                        .defaultValue("normal").build())
                .field(FieldDef.of("workflow_state", FieldType.SELECTION)
                        .selection("draft", "reviewing", "approved", "rejected", "published")
                        .required(true).defaultValue("draft").build())
                .field(FieldDef.of("owner_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("set_null").build())
                .field(FieldDef.of("author_unit_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).ondelete("set_null").build())
                .field(FieldDef.of("access_scope", FieldType.SELECTION)
                        .selection("public", "unit", "restricted", "private")
                        .required(true).defaultValue("private").build())
                .field(FieldDef.of("review_round", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("published_on", FieldType.CHAR).build())
                .method("add_version", (c, a) -> DocumentService.addVersion(Env.of(c.env), c.ids,
                        arg(a, 0), arg(a, 1), arg(a, 2)))
                .method("action_activate", (c, a) -> DocumentService.transition(
                        Env.of(c.env), c.ids, "active"))
                .method("action_archive", (c, a) -> DocumentService.transition(
                        Env.of(c.env), c.ids, "archived"))
                .method("create_share", (c, a) -> DocumentService.createShare(
                        Env.of(c.env), c.ids, arg(a, 0)))
                .method("submit_review", (c, a) -> DocumentWorkflowService.submitReview(
                        Env.of(c.env), firstId(c.ids), arg(a, 0)))
                .method("publish", (c, a) -> DocumentWorkflowService.publish(
                        Env.of(c.env), firstId(c.ids), arg(a, 0)))
                .method("set_access_scope", (c, a) -> DocumentAccessService.setScope(
                        Env.of(c.env), firstId(c.ids),
                        arg(a, 0) == null ? null : String.valueOf(arg(a, 0))))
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

    private static ModelDef orgUnit() {
        return ModelDef.define("document", ORG_UNIT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).ondelete("set_null").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    private static ModelDef orgMember() {
        return ModelDef.define("document", ORG_MEMBER)
                .recName("role")
                .field(FieldDef.of("unit_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE)
                        .comodel("res.users").required(true).ondelete("cascade").build())
                .field(FieldDef.of("role", FieldType.SELECTION)
                        .selection("member", "manager")
                        .required(true).defaultValue("member").build())
                .build();
    }

    private static ModelDef access() {
        return ModelDef.define("document", ACCESS)
                .recName("level")
                .field(FieldDef.of("document_id", FieldType.MANY2ONE)
                        .comodel(DOCUMENT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("unit_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).ondelete("cascade").build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("cascade").build())
                .field(FieldDef.of("level", FieldType.SELECTION)
                        .selection("read", "execute")
                        .required(true).defaultValue("read").build())
                .build();
    }

    private static ModelDef review() {
        return ModelDef.define("document", REVIEW)
                .recName("state")
                .field(FieldDef.of("document_id", FieldType.MANY2ONE)
                        .comodel(DOCUMENT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("reviewer_id", FieldType.MANY2ONE)
                        .comodel("res.users").required(true).ondelete("cascade").build())
                .field(FieldDef.of("version_id", FieldType.MANY2ONE)
                        .comodel(VERSION).ondelete("set_null").build())
                .field(FieldDef.of("round", FieldType.INTEGER).required(true).defaultValue(1).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("pending", "approved", "rejected")
                        .required(true).defaultValue("pending").build())
                .field(FieldDef.of("opinion", FieldType.TEXT).build())
                .field(FieldDef.of("decided_on", FieldType.CHAR).build())
                .method("approve", (c, a) -> DocumentWorkflowService.decideReview(
                        Env.of(c.env), firstId(c.ids), true, arg(a, 0)))
                .method("reject", (c, a) -> DocumentWorkflowService.decideReview(
                        Env.of(c.env), firstId(c.ids), false, arg(a, 0)))
                .build();
    }

    private static ModelDef distribution() {
        return ModelDef.define("document", DISTRIBUTION)
                .recName("state")
                .field(FieldDef.of("document_id", FieldType.MANY2ONE)
                        .comodel(DOCUMENT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("unit_id", FieldType.MANY2ONE)
                        .comodel(ORG_UNIT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("pending", "received", "executing", "completed")
                        .required(true).defaultValue("pending").build())
                .field(FieldDef.of("note", FieldType.TEXT).build())
                .field(FieldDef.of("updated_at", FieldType.CHAR).build())
                .method("action_receive", (c, a) -> DocumentWorkflowService.transitionDistribution(
                        Env.of(c.env), firstId(c.ids), "received", arg(a, 0)))
                .method("action_execute", (c, a) -> DocumentWorkflowService.transitionDistribution(
                        Env.of(c.env), firstId(c.ids), "executing", arg(a, 0)))
                .method("action_complete", (c, a) -> DocumentWorkflowService.transitionDistribution(
                        Env.of(c.env), firstId(c.ids), "completed", arg(a, 0)))
                .build();
    }

    private static ModelDef audit() {
        return ModelDef.define("document", AUDIT)
                .recName("action")
                .field(FieldDef.of("document_id", FieldType.MANY2ONE)
                        .comodel(DOCUMENT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("action", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("from_state", FieldType.CHAR).build())
                .field(FieldDef.of("to_state", FieldType.CHAR).build())
                .field(FieldDef.of("actor_uid", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("detail", FieldType.TEXT).build())
                .field(FieldDef.of("ref_model", FieldType.CHAR).build())
                .field(FieldDef.of("ref_id", FieldType.INTEGER).build())
                .field(FieldDef.of("recorded_at", FieldType.CHAR).required(true).build())
                .build();
    }

    private static ModelDef attachment() {
        return ModelDef.define("document", ATTACHMENT)
                .recName("name")
                .field(FieldDef.of("document_id", FieldType.MANY2ONE)
                        .comodel(DOCUMENT).required(true).ondelete("cascade").build())
                .field(FieldDef.of("attachment_id", FieldType.MANY2ONE)
                        .comodel("ir.attachment").required(true).ondelete("cascade").build())
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .build();
    }
}
