package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Odoo 19 ir.attachment semantics over jodoo's generic Store: content-derived
 * metadata (SHA-1, size, mimetype, indexed text), URL validation, self-reference
 * protection, resource linkage, access tokens and content-based deduplication.
 */
public final class AttachmentService {
    public static final String MODEL = IrDefs.IR_ATTACHMENT;
    public static final List<String> TYPES = List.of("url", "binary");
    public static final int MAX_URL_LENGTH = 1024;
    public static final String EMPTY_CHECKSUM =
            "da39a3ee5e6b4b0d3255bfef95601890afd80709";

    /** Fields maintained by the server, never accepted verbatim from clients. */
    public static final Set<String> DERIVED_FIELDS = Set.of(
            "res_name", "file_size", "checksum", "mimetype", "index_content", "store_fname",
            "image_width", "image_height");

    /** Active content that Odoo downgrades to text/plain without view write access. */
    private static final Set<String> RESTRICTED_MIMETYPES = Set.of(
            "text/html", "application/xhtml+xml", "application/xml", "text/xml", "image/svg+xml");

    private static final Map<String, String> EXTENSION_MIMETYPES = Map.ofEntries(
            Map.entry("txt", "text/plain"),
            Map.entry("md", "text/plain"),
            Map.entry("csv", "text/csv"),
            Map.entry("json", "application/json"),
            Map.entry("html", "text/plain"),
            Map.entry("htm", "text/plain"),
            Map.entry("xml", "text/plain"),
            Map.entry("svg", "text/plain"),
            Map.entry("css", "text/css"),
            Map.entry("js", "text/javascript"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("zip", "application/zip"),
            Map.entry("gz", "application/gzip"));

    private AttachmentService() {}

    /** Validates attachment semantics, computes derived fields and creates one row. */
    public static int validateAndCreate(Env env, Map<String, Object> vals) throws Exception {
        return validateAndCreate(env, vals, null);
    }

    /** Like {@link #validateAndCreate(Env, Map)}, storing binary content in a filestore when provided. */
    public static int validateAndCreate(Env env, Map<String, Object> vals,
                                        AttachmentFilestore filestore) throws Exception {
        Map<String, Object> clean = prepare(env, vals, null, null, filestore);
        return env.inTransaction(() -> {
            int id = env.create(MODEL, clean);
            checkSelfReference(env, id, id);
            return id;
        });
    }

    /** Validates attachment semantics, recomputes derived fields and updates rows. */
    public static void validateAndWrite(Env env, Collection<Integer> ids,
                                        Map<String, Object> vals) throws Exception {
        validateAndWrite(env, ids, vals, null);
    }

    /** Like {@link #validateAndWrite(Env, Collection, Map)}, with filestore storage. */
    public static void validateAndWrite(Env env, Collection<Integer> ids,
                                        Map<String, Object> vals,
                                        AttachmentFilestore filestore) throws Exception {
        List<Integer> target = List.copyOf(ids);
        Map<String, Object> existing = target.isEmpty() ? Map.of()
                : firstRow(env, target);
        Map<String, Object> clean = prepare(env, vals, target, existing, filestore);
        env.inTransaction(() -> {
            if (!clean.isEmpty()) env.write(MODEL, target, clean);
            for (int id : target) checkSelfReference(env, id, null);
            return null;
        });
    }

    /** Generates a UUID access token per attachment, reusing an existing one. */
    public static Map<Integer, String> generateAccessTokens(Env env, Collection<Integer> ids)
            throws Exception {
        Map<Integer, String> out = new LinkedHashMap<>();
        env.inTransaction(() -> {
            for (int id : ids) {
                Object existing = env.read(MODEL, id, "access_token");
                String token = existing == null || String.valueOf(existing).isBlank()
                        ? UUID.randomUUID().toString() : String.valueOf(existing);
                if (!token.equals(existing))
                    env.write(MODEL, List.of(id), Map.of("access_token", token));
                out.put(id, token);
            }
            return null;
        });
        return out;
    }

    /** Reuses an existing attachment with the same checksum, size and mimetype, else creates one. */
    public static int createUnique(Env env, Map<String, Object> vals) throws Exception {
        Map<String, Object> clean = prepare(env, vals, null, null, null);
        List<Object> domain = List.of(
                List.of("checksum", "=", clean.get("checksum")),
                List.of("file_size", "=", clean.get("file_size")),
                List.of("mimetype", "=", clean.get("mimetype")));
        List<Integer> existing = env.search(MODEL, Query.of().domain(domain));
        if (!existing.isEmpty()) return existing.get(0);
        return validateAndCreate(env, vals);
    }

    // ---------- pure helpers ----------

    /** SHA-1 hex digest of decoded content (40 lowercase characters). */
    public static String checksum(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(bytes);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    /** Infers a normalized mimetype from an explicit value, or from name/url extension. */
    public static String mimetype(String declared, String name, String url) {
        String raw = declared != null && !declared.isBlank()
                ? declared.trim().toLowerCase(Locale.ROOT)
                : guessFromExtension(name, url);
        if (raw == null || raw.isBlank()) return "application/octet-stream";
        return RESTRICTED_MIMETYPES.contains(raw) ? "text/plain" : raw;
    }

    /** Extracts printable ASCII runs of at least four characters from text content. */
    public static String indexContent(byte[] bytes, String mimetype) {
        if (mimetype == null || (!mimetype.startsWith("text/")
                && !"application/json".equals(mimetype))) return null;
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        List<String> runs = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean printable = c == '\t' || c == '\n' || c == '\r' || (c >= 32 && c <= 126);
            if (printable) {
                run.append(c);
            } else {
                if (run.length() >= 4) runs.add(run.toString().trim());
                run.setLength(0);
            }
        }
        if (run.length() >= 4) runs.add(run.toString().trim());
        return runs.isEmpty() ? null : String.join(" ", runs);
    }

    // ---------- validation ----------

    private static Map<String, Object> prepare(Env env, Map<String, Object> vals,
                                               Collection<Integer> target,
                                               Map<String, Object> existing,
                                               AttachmentFilestore filestore) throws Exception {
        if (existing == null) existing = Map.of();
        String declaredMimetype = str(vals.get("mimetype"));
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : vals.entrySet())
            if (!DERIVED_FIELDS.contains(e.getKey())) out.put(e.getKey(), e.getValue());
        String type = str(out.containsKey("type") ? out.get("type") : existing.get("type"));
        if (type != null && !TYPES.contains(type))
            throw new IllegalArgumentException("invalid ir.attachment type: " + type);
        String url = str(out.containsKey("url") ? out.get("url") : existing.get("url"));
        if (url != null && url.length() > MAX_URL_LENGTH)
            throw new IllegalArgumentException("ir.attachment.url exceeds " + MAX_URL_LENGTH);
        if ("url".equals(type) && (url == null || url.isBlank()))
            throw new IllegalArgumentException("ir.attachment type=url requires url");

        String name = str(out.containsKey("name") ? out.get("name") : existing.get("name"));
        String datas = str(out.get("datas"));
        String dbDatas = str(out.get("db_datas"));
        boolean hasDatas = out.containsKey("datas");
        boolean hasDbDatas = out.containsKey("db_datas");
        if (hasDatas && hasDbDatas && !java.util.Objects.equals(datas, dbDatas))
            throw new IllegalArgumentException("conflicting datas and db_datas");
        String content = hasDatas ? datas : hasDbDatas ? dbDatas
                : str(existing.get("datas"));
        boolean binaryContent = !("url".equals(type) && !hasDatas && !hasDbDatas);
        byte[] bytes = binaryContent ? decode(content) : null;
        String mime = mimetype(declaredMimetype != null ? declaredMimetype
                : str(existing.get("mimetype")), name, url);
        int imageWidth = 0, imageHeight = 0;
        if (bytes != null) {
            if (hasDatas || hasDbDatas) {
                AttachmentImageProcessor.Processed processed =
                        AttachmentImageProcessor.process(bytes, mime);
                bytes = processed.bytes();
                imageWidth = processed.width();
                imageHeight = processed.height();
            } else {
                int[] dims = AttachmentImageProcessor.dimensions(bytes, mime);
                if (dims != null) { imageWidth = dims[0]; imageHeight = dims[1]; }
            }
            String normalized = Base64.getEncoder().encodeToString(bytes);
            if (hasDatas || hasDbDatas) {
                out.put("datas", normalized);
                out.put("db_datas", normalized);
                out.put("store_fname", filestore == null ? null : filestore.put(bytes));
            }
            out.put("checksum", checksum(bytes));
            out.put("file_size", bytes.length);
            out.put("image_width", imageWidth == 0 ? null : imageWidth);
            out.put("image_height", imageHeight == 0 ? null : imageHeight);
            out.put("index_content", indexContent(bytes, mime));
        } else {
            out.put("datas", null);
            out.put("db_datas", null);
            out.put("checksum", null);
            out.put("store_fname", null);
            out.put("file_size", null);
            out.put("image_width", null);
            out.put("image_height", null);
            out.put("index_content", null);
        }
        out.put("mimetype", mime);
        out.put("res_name", resolveResName(env,
                str(out.containsKey("res_model") ? out.get("res_model") : existing.get("res_model")),
                intOrNull(out.containsKey("res_id") ? out.get("res_id") : existing.get("res_id"))));
        return out;
    }

    private static String resolveResName(Env env, String model, Integer id) throws Exception {
        if ((model == null || model.isBlank()) && id == null) return null;
        if (id != null && (model == null || model.isBlank()))
            throw new IllegalArgumentException("ir.attachment.res_id requires res_model");
        if (model == null || model.isBlank()) return null;
        jodoo.core.meta.Model target = env.reg.model(model);
        if (target == null || target.abstractModel)
            throw new IllegalArgumentException("unknown ir.attachment.res_model: " + model);
        if (id == null) return null;
        if (env.store.get(model, id) == null)
            throw new IllegalArgumentException("missing ir.attachment resource " + model + "#" + id);
        List<Map<String, Object>> names = env.nameGet(model, List.of(id));
        return names.isEmpty() ? null : str(names.get(0).get("name"));
    }

    private static void checkSelfReference(Env env, int id, Integer createdId) throws Exception {
        Object model = env.read(MODEL, id, "res_model");
        Object resId = env.read(MODEL, id, "res_id");
        int targetId = createdId != null ? createdId : id;
        if (MODEL.equals(model) && resId instanceof Number n && n.intValue() == targetId)
            throw new IllegalArgumentException("ir.attachment cannot attach to itself: #" + targetId);
    }

    private static byte[] decode(String base64) {
        if (base64 == null || base64.isBlank()) return new byte[0];
        try {
            return Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid base64 datas for ir.attachment", e);
        }
    }

    private static String guessFromExtension(String name, String url) {
        String ext = extension(name);
        if (ext == null) ext = extension(url == null ? null : url.split("[?#]", 2)[0]);
        return ext == null ? null : EXTENSION_MIMETYPES.get(ext);
    }

    private static String extension(String value) {
        if (value == null) return null;
        int dot = value.lastIndexOf('.');
        if (dot < 0 || dot == value.length() - 1) return null;
        return value.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> firstRow(Env env, Collection<Integer> ids) throws Exception {
        List<Map<String, Object>> rows = env.searchRead(MODEL,
                List.of(List.of("id", "in", List.copyOf(ids))),
                List.of("name", "type", "url", "datas", "db_datas", "mimetype",
                        "res_model", "res_id"));
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Integer intOrNull(Object o) {
        if (o == null) return null;
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
}
