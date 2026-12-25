package jodoo.core.web;

import jodoo.core.ir.AttachmentFilestore;
import jodoo.core.ir.AttachmentService;
import jodoo.core.ir.AttachmentServing;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Odoo-style persistence of generated ES-module bundles as public {@code ir.attachment}
 * records. Attachments are named by bundle and content-addressed version, materialized
 * idempotently in a two-phase pass (reserve ids, then write sources referencing those
 * ids), and loaded over HTTP through {@code /web/content/<id>}.
 */
public final class EsModuleAttachmentService {
    public static final String PREFIX = "web.esm.";
    public static final String MIMETYPE = "application/javascript";
    private static final Pattern VERSION = Pattern.compile("^[a-f0-9]{16}$");
    private static final byte[] PLACEHOLDER = "// jodoo ES module attachment\n"
            .getBytes(StandardCharsets.UTF_8);
    private static final Object LOCK = new Object();

    private EsModuleAttachmentService() {}

    public record Ref(String name, String version, String url, int id) {
        public Map<String, Object> descriptor() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("version", version);
            out.put("url", url);
            out.put("attachment_id", id);
            return out;
        }
    }

    private record Target(String key, String name, String version, byte[] source) {}

    /** Returns HTTP attachment references for the bridge and all declared ES-module bundles. */
    public static Map<String, Ref> ensure(Env root, ModuleManager modules,
                                          AttachmentFilestore filestore) throws Exception {
        synchronized (LOCK) {
            Map<String, String> versions = EsModuleBundler.versions(modules);
            String bridgeVersion = EsModuleBundler.bridgeVersion();
            List<Target> targets = new ArrayList<>();
            targets.add(new Target("bridge", PREFIX + "bridge." + bridgeVersion + ".js",
                    bridgeVersion, EsModuleBundler.bridgeSource().getBytes(StandardCharsets.UTF_8)));
            for (String bundle : EsModuleBundler.BUNDLES.keySet())
                targets.add(new Target(bundle,
                        PREFIX + bundle + "." + versions.get(bundle) + ".js",
                        versions.get(bundle), null));

            Map<String, Integer> ids = new LinkedHashMap<>();
            for (Target t : targets) {
                List<Map<String, Object>> rows = byName(root, t.name());
                if (rows.isEmpty()) {
                    Map<String, Object> vals = new LinkedHashMap<>();
                    vals.put("name", t.name());
                    vals.put("type", "binary");
                    vals.put("mimetype", MIMETYPE);
                    vals.put("public", true);
                    vals.put("url", "/web/content");
                    vals.put("datas", Base64.getEncoder().encodeToString(PLACEHOLDER));
                    ids.put(t.key(), AttachmentService.validateAndCreate(root, vals, filestore));
                } else {
                    ids.put(t.key(), ((Number) rows.get(0).get("id")).intValue());
                }
            }
            Map<String, String> urls = new LinkedHashMap<>();
            for (Target t : targets) urls.put(t.key(), "/web/content/" + ids.get(t.key()));

            Map<String, Ref> out = new LinkedHashMap<>();
            for (Target t : targets) {
                byte[] source = t.source() != null ? t.source()
                        : EsModuleBundler.build(modules, t.key(), urls).source()
                                .getBytes(StandardCharsets.UTF_8);
                String checksum = AttachmentService.checksum(source);
                Object checksumRow = root.read(AttachmentService.MODEL,
                        ids.get(t.key()), "checksum");
                if (!checksum.equals(String.valueOf(checksumRow))) {
                    Map<String, Object> vals = new LinkedHashMap<>();
                    vals.put("datas", Base64.getEncoder().encodeToString(source));
                    AttachmentService.validateAndWrite(root, List.of(ids.get(t.key())), vals,
                            filestore);
                }
                out.put(t.key(), new Ref(t.name(), t.version(), urls.get(t.key()),
                        ids.get(t.key())));
            }
            return out;
        }
    }

    /** Resolves generated attachment content with the standard public/ACL checks. */
    public static AttachmentServing.Content content(Env root, int callerUid,
                                                    jodoo.core.orm.AccessControl acl,
                                                    int attachmentId,
                                                    AttachmentFilestore filestore) throws Exception {
        return AttachmentServing.resolve(root, callerUid, acl, attachmentId, null, filestore);
    }

    /** Finds the attachment id for a bridge or versioned bundle name, or -1 when absent. */
    public static int attachmentId(Env root, String bundle, String version) {
        if (version == null || !VERSION.matcher(version).matches()) return -1;
        String name = "bridge".equals(bundle)
                ? PREFIX + "bridge." + version + ".js"
                : PREFIX + bundle + "." + version + ".js";
        List<Map<String, Object>> rows = byName(root, name);
        return rows.isEmpty() ? -1 : ((Number) rows.get(0).get("id")).intValue();
    }

    private static List<Map<String, Object>> byName(Env root, String name) {
        return root.searchRead(AttachmentService.MODEL,
                Query.of().domain(List.of(List.of("name", "=", name))), List.of("id", "checksum"));
    }
}
