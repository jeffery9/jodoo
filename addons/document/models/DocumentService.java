package jodoo.addons.document.models;

import jodoo.core.expr.Values;
import jodoo.core.ir.AttachmentService;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Document versioning, lifecycle and sharing over the generic Store. Content
 * metadata uses the same SHA-1, size and MIME derivation rules as
 * {@link AttachmentService}; every write runs through the caller's {@link Env}.
 */
public final class DocumentService {
    public static final int MAX_BASE64_LENGTH = 16 * 1024 * 1024;
    public static final int MAX_NAME_LENGTH = 512;
    public static final int MAX_NOTE_LENGTH = 4096;
    public static final int MAX_TOKEN_LENGTH = 256;

    private DocumentService() {}

    /** Adds an immutable content version and advances the document's current metadata. */
    public static int addVersion(Env env, Collection<Integer> ids, Object content,
                                 Object name, Object note) throws Exception {
        int documentId = firstId(ids);
        Map<String, Object> document = row(env, DocumentDefs.DOCUMENT, documentId);
        if ("archived".equals(str(document.get("state"))))
            throw new IllegalStateException("archived document cannot receive new versions");
        byte[] bytes = decode(content);
        String documentName = str(document.get("name"));
        String versionName = name == null ? documentName : str(name).trim();
        if (versionName == null || versionName.isBlank()) versionName = documentName;
        if (versionName == null || versionName.isBlank()) versionName = "document";
        if (versionName.length() > MAX_NAME_LENGTH)
            throw new IllegalArgumentException("version name is too long");
        String versionNote = note == null ? null : str(note);
        if (versionNote != null && versionNote.length() > MAX_NOTE_LENGTH)
            throw new IllegalArgumentException("version note is too long");
        String normalized = Base64.getEncoder().encodeToString(bytes);
        String checksum = AttachmentService.checksum(bytes);
        String mimetype = AttachmentService.mimetype(null, versionName, null);
        int versionNo = (document.get("version_no") instanceof Number n ? n.intValue() : 0) + 1;

        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("document_id", documentId);
        vals.put("version_no", versionNo);
        vals.put("name", versionName);
        if (versionNote != null) vals.put("note", versionNote);
        vals.put("datas", normalized);
        vals.put("checksum", checksum);
        vals.put("file_size", bytes.length);
        vals.put("mimetype", mimetype);
        final String auditVersionName = versionName;
        return env.inTransaction(() -> {
            int versionId = env.create(DocumentDefs.VERSION, vals);
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("version_no", versionNo);
            patch.put("checksum", checksum);
            patch.put("file_size", bytes.length);
            patch.put("mimetype", mimetype);
            env.write(DocumentDefs.DOCUMENT, List.of(documentId), patch);
            DocumentAuditService.record(env, documentId, "version_added",
                    str(document.get("workflow_state")), str(document.get("workflow_state")),
                    DocumentDefs.VERSION, versionId, auditVersionName);
            return versionId;
        });
    }

    /** Transitions documents to active or archived while rejecting invalid moves. */
    public static boolean transition(Env env, Collection<Integer> ids, String target) throws Exception {
        if (!"active".equals(target) && !"archived".equals(target))
            throw new IllegalArgumentException("unsupported document state: " + target);
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("record ids are required");
        List<Integer> targetIds = List.copyOf(ids);
        return env.inTransaction(() -> {
            for (int id : targetIds) {
                Map<String, Object> document = row(env, DocumentDefs.DOCUMENT, id);
                String state = str(document.get("state"));
                if ("active".equals(target)) {
                    if ("archived".equals(state))
                        throw new IllegalStateException("archived document cannot be reactivated");
                    if (!"active".equals(state))
                        env.write(DocumentDefs.DOCUMENT, List.of(id), Map.of("state", "active"));
                } else if (!"archived".equals(state)) {
                    env.write(DocumentDefs.DOCUMENT, List.of(id), Map.of("state", "archived"));
                }
            }
            return true;
        });
    }

    /** Creates a unique share token with an optional ISO expiry date. */
    public static int createShare(Env env, Collection<Integer> ids, Object expiresOn) throws Exception {
        int documentId = firstId(ids);
        Map<String, Object> document = row(env, DocumentDefs.DOCUMENT, documentId);
        if ("archived".equals(str(document.get("state"))))
            throw new IllegalStateException("archived document cannot be shared");
        String expiry = expiresOn == null ? null : str(expiresOn).trim();
        if (expiry != null && expiry.isEmpty()) expiry = null;
        if (expiry != null) {
            LocalDate date;
            try {
                date = LocalDate.parse(expiry);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("invalid share expiry date");
            }
            if (date.isBefore(LocalDate.now()))
                throw new IllegalArgumentException("share expiry is in the past");
            expiry = date.toString();
        }
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("document_id", documentId);
        vals.put("token", UUID.randomUUID().toString());
        if (expiry != null) vals.put("expires_on", expiry);
        vals.put("revoked", false);
        return env.create(DocumentDefs.SHARE, vals);
    }

    /** Revokes share rows without deleting their audit history. */
    public static boolean revokeShare(Env env, Collection<Integer> ids) throws Exception {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("record ids are required");
        List<Integer> targetIds = List.copyOf(ids);
        return env.inTransaction(() -> {
            for (int id : targetIds) row(env, DocumentDefs.SHARE, id);
            for (int id : targetIds)
                env.write(DocumentDefs.SHARE, List.of(id), Map.of("revoked", true));
            return true;
        });
    }

    /** Links an uploaded {@code ir.attachment} to a document and audits the link. */
    public static int linkAttachment(Env env, int documentId, int attachmentId)
            throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> document = row(env, DocumentDefs.DOCUMENT, documentId);
        if ("archived".equals(str(document.get("state"))))
            throw new IllegalStateException("archived document cannot link attachments");
        if (!DocumentAccessService.canManage(env, document, env.uid))
            throw new IllegalStateException("not allowed to link attachments to document");
        Map<String, Object> attachment = row(env, "ir.attachment", attachmentId);
        String name = str(attachment.get("name"));
        if (name == null || name.isBlank()) name = "attachment";
        if (name.length() > MAX_NAME_LENGTH)
            throw new IllegalArgumentException("attachment name is too long");
        List<Integer> existing = env.search(DocumentDefs.ATTACHMENT, Query.of().domain(
                List.of(List.of("document_id", "=", documentId),
                        List.of("attachment_id", "=", attachmentId))));
        if (!existing.isEmpty()) return existing.get(0);
        final String linkName = name;
        return env.inTransaction(() -> {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("document_id", documentId);
            vals.put("attachment_id", attachmentId);
            vals.put("name", linkName);
            vals.put("sequence", 10);
            int linkId = env.create(DocumentDefs.ATTACHMENT, vals);
            DocumentAuditService.record(env, documentId, "attachment_linked",
                    str(document.get("workflow_state")), str(document.get("workflow_state")),
                    DocumentDefs.ATTACHMENT, linkId,
                    "attachment=" + attachmentId + " name=" + linkName);
            return linkId;
        });
    }

    /** Resolves a live share token to its document id, or 0 when refused. */    public static int resolveShare(Env env, String token) throws Exception {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) return 0;
        List<Map<String, Object>> shares = env.searchRead(DocumentDefs.SHARE,
                Query.of().domain(List.of(List.of("token", "=", token))).limit(1), List.of());
        if (shares.isEmpty()) return 0;
        Map<String, Object> share = shares.get(0);
        if (Values.bool(share.get("revoked"))) return 0;
        String expiry = str(share.get("expires_on"));
        if (expiry != null && !expiry.isBlank()) {
            try {
                if (LocalDate.parse(expiry).isBefore(LocalDate.now())) return 0;
            } catch (DateTimeParseException e) {
                return 0;
            }
        }
        if (!(share.get("document_id") instanceof Number n)) return 0;
        int documentId = n.intValue();
        if (documentId <= 0) return 0;
        List<Map<String, Object>> documents = env.searchRead(DocumentDefs.DOCUMENT,
                Query.of().domain(List.of(List.of("id", "=", documentId))).limit(1), List.of());
        if (documents.isEmpty()) return 0;
        if ("archived".equals(str(documents.get(0).get("state")))) return 0;
        if (!DocumentAccessService.canRead(env, documentId, env.uid)) return 0;
        return documentId;
    }

    private static byte[] decode(Object content) {
        if (content == null) throw new IllegalArgumentException("version content is required");
        String raw = str(content).trim();
        if (raw.length() > MAX_BASE64_LENGTH)
            throw new IllegalArgumentException("version content is too large");
        try {
            return Base64.getDecoder().decode(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid base64 version content");
        }
    }

    private static int firstId(Collection<Integer> ids) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("record ids are required");
        return ids.iterator().next();
    }

    private static Map<String, Object> row(Env env, String model, int id) throws Exception {
        List<Map<String, Object>> rows = env.searchRead(model,
                Query.of().domain(List.of(List.of("id", "=", id))).limit(1), List.of());
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown " + model + ": #" + id);
        return rows.get(0);
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
