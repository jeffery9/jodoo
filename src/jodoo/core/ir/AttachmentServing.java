package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * HTTP attachment serving and upload over {@code ir.attachment} with explicit access
 * control and optional content-addressed filestore.
 *
 * <p>Metadata is read through a root {@link Env} so {@code public} and access-token
 * links are reachable without a session; every other caller must pass ACL read on
 * {@code ir.attachment} and, when linked, on the referenced record. This is an explicit
 * system read for authorization (like Odoo's binary handler), not an implicit bypass of
 * {@code AclService} for business tools.</p>
 */
public final class AttachmentServing {
    public record Content(byte[] bytes, String mimetype, String filename, boolean inline) {}

    private AttachmentServing() {}

    /** Resolves content for an attachment id, enforcing public/token/ACL authorization. */
    public static Content resolve(Env root, int callerUid, AccessControl acl, int id,
                                  String token, AttachmentFilestore filestore) throws Exception {
        List<Map<String, Object>> found = root.searchRead(AttachmentService.MODEL,
                List.of(List.of("id", "=", id)), List.of());
        if (found.isEmpty()) throw new IllegalArgumentException("unknown ir.attachment: #" + id);
        Map<String, Object> row = found.get(0);
        boolean publicAttachment = Values.bool(row.get("public"));
        String accessToken = str(row.get("access_token"));
        boolean tokenOk = token != null && !token.isBlank() && accessToken != null
                && !accessToken.isBlank()
                && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                        accessToken.getBytes(StandardCharsets.UTF_8));
        boolean superuser = callerUid == Env.SUPERUSER_ID;
        if (!publicAttachment && !tokenOk && !superuser) {
            if (callerUid <= 0) throw denied(callerUid);
            Env caller = new Env(root.reg, root.store, callerUid, acl);
            if (caller.searchRead(AttachmentService.MODEL,
                    List.of(List.of("id", "=", id)), List.of("id")).isEmpty())
                throw denied(callerUid);
            String resModel = str(row.get("res_model"));
            Integer resId = intOrNull(row.get("res_id"));
            if (resModel != null && !resModel.isBlank() && resId != null
                    && root.reg.model(resModel) != null) {
                if (caller.searchRead(resModel, List.of(List.of("id", "=", resId)),
                        List.of("id")).isEmpty())
                    throw denied(callerUid);
            }
        }
        byte[] bytes = null;
        String digest = str(row.get("checksum"));
        if (filestore != null && digest != null) {
            try {
                bytes = filestore.get(digest);
            } catch (IllegalArgumentException ignored) {
                bytes = null; // invalid stored checksum: fall back to inline datas
            }
        }
        if (bytes == null) {
            Object raw = row.get("datas") != null ? row.get("datas") : row.get("db_datas");
            if (raw == null) bytes = new byte[0];
            else {
                try {
                    bytes = Base64.getDecoder().decode(String.valueOf(raw).trim());
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("invalid attachment datas", e);
                }
            }
        }
        String mimetype = AttachmentService.mimetype(str(row.get("mimetype")),
                str(row.get("name")), str(row.get("url")));
        return new Content(bytes, mimetype, str(row.get("name")),
                !"text/plain".equals(mimetype) || superuser);
    }

    /** Uploads bytes as a single {@code ir.attachment}, writing them to the filestore when set. */
    public static int upload(Env env, String name, String resModel, Integer resId,
                             byte[] bytes, String mimetype, AttachmentFilestore filestore)
            throws Exception {
        if (bytes == null) throw new IllegalArgumentException("bytes are required");
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("type", "binary");
        if (resModel != null) vals.put("res_model", resModel);
        if (resId != null) vals.put("res_id", resId);
        if (mimetype != null) vals.put("mimetype", mimetype);
        vals.put("datas", Base64.getEncoder().encodeToString(bytes));
        return AttachmentService.validateAndCreate(env, vals, filestore);
    }

    /** Removes filestore files that are no longer referenced by any attachment. */
    public static int gc(Env root, AttachmentFilestore filestore) throws Exception {
        Set<String> referenced = new HashSet<>();
        for (Map<String, Object> row : root.searchRead(AttachmentService.MODEL,
                List.of(), List.of("checksum", "store_fname"))) {
            addIfChecksum(referenced, row.get("checksum"));
            addIfChecksum(referenced, row.get("store_fname"));
        }
        return filestore.gc(referenced);
    }

    private static AccessError denied(int uid) {
        return new AccessError(AttachmentService.MODEL, "read", uid, List.of());
    }

    private static void addIfChecksum(Collection<String> out, Object value) {
        if (value == null) return;
        String s = String.valueOf(value);
        if (s.matches("^[a-f0-9]{40}$")) out.add(s);
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Integer intOrNull(Object o) {
        if (o == null) return null;
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
}
