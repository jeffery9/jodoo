package jodoo.core.ir;

import jodoo.core.meta.Model;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Delayed orphan-cleanup checklist for {@code ir.attachment} and its filestore.
 *
 * <p>Cleanup is deliberately two-phase: {@link #checklist} produces an explicit
 * checklist of orphaned rows and unreferenced checksums without mutating anything,
 * so operators can inspect or delay the run; {@link #cleanup} re-verifies every
 * candidate before unlinking through {@link Env} (ACL enforced) and calls
 * {@link AttachmentFilestore#gc} over the remaining references. Attachments whose
 * {@code res_model} is not installed in the current {@link jodoo.core.meta.Registry}
 * are never treated as orphans, so uninstalling an addon does not discard data.</p>
 */
public final class AttachmentMaintenance {
    public record Item(int id, String resModel, Integer resId, String reason) {}
    public record Checklist(List<Item> attachments, List<String> unreferencedChecksums,
                            long createdAtMillis) {
        public Checklist {
            attachments = List.copyOf(attachments);
            unreferencedChecksums = List.copyOf(unreferencedChecksums);
        }
        public boolean isEmpty() { return attachments.isEmpty() && unreferencedChecksums.isEmpty(); }
    }
    public record CleanupResult(int deletedAttachments, int removedFiles, boolean dryRun) {}

    private AttachmentMaintenance() {}

    /** Builds a non-mutating checklist of orphaned attachments and unreferenced filestore files. */
    public static Checklist checklist(Env env, AttachmentFilestore filestore) throws Exception {
        return build(env, filestore);
    }

    /** Applies a previously produced checklist after re-verifying each candidate. */
    public static CleanupResult cleanup(Env env, AttachmentFilestore filestore,
                                        Checklist plan, boolean dryRun) throws Exception {
        if (plan == null) throw new IllegalArgumentException("checklist is required");
        if (dryRun) return new CleanupResult(0, 0, true);
        List<Integer> toDelete = new ArrayList<>();
        for (Item item : plan.attachments()) {
            if (reason(env, item.id(), item.resModel(), item.resId()) != null)
                toDelete.add(item.id());
        }
        if (!toDelete.isEmpty()) env.unlink(AttachmentService.MODEL, toDelete);
        Set<String> remaining = referencedChecksums(env);
        int removed = filestore == null ? 0 : filestore.gc(remaining);
        return new CleanupResult(toDelete.size(), removed, false);
    }

    /** Convenience two-phase cleanup in one call. */
    public static CleanupResult cleanupOrphans(Env env, AttachmentFilestore filestore,
                                               boolean dryRun) throws Exception {
        return cleanup(env, filestore, checklist(env, filestore), dryRun);
    }

    private static Checklist build(Env env, AttachmentFilestore filestore) throws Exception {
        List<Map<String, Object>> rows = env.searchRead(AttachmentService.MODEL,
                List.of(), List.of("id", "res_model", "res_id", "checksum"));
        Set<String> referenced = new HashSet<>();
        List<Item> orphans = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String checksum = str(row.get("checksum"));
            if (checksum != null && !checksum.isBlank()) referenced.add(checksum);
            Integer id = number(row.get("id"));
            String resModel = str(row.get("res_model"));
            Integer resId = number(row.get("res_id"));
            String why = reason(env, id, resModel, resId);
            if (why != null) orphans.add(new Item(id, resModel, resId, why));
        }
        List<String> unreferenced = new ArrayList<>();
        if (filestore != null) {
            for (String checksum : filestore.checksums())
                if (!referenced.contains(checksum)) unreferenced.add(checksum);
            java.util.Collections.sort(unreferenced);
        }
        return new Checklist(orphans, unreferenced, System.currentTimeMillis());
    }

    private static Set<String> referencedChecksums(Env env) throws Exception {
        Set<String> out = new HashSet<>();
        for (Map<String, Object> row : env.searchRead(AttachmentService.MODEL,
                List.of(), List.of("checksum"))) {
            String checksum = str(row.get("checksum"));
            if (checksum != null && !checksum.isBlank()) out.add(checksum);
        }
        return out;
    }

    private static String reason(Env env, Integer id, String resModel, Integer resId) {
        if (id == null) return null;
        if (resId != null && (resModel == null || resModel.isBlank())) return "missing res_model";
        if (resModel == null || resModel.isBlank() || resId == null) return null;
        Model target = env.reg.model(resModel);
        if (target == null || target.abstractModel) return null;
        if (env.store.get(resModel, resId) == null) return "missing linked record";
        return null;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Integer number(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(o)); }
        catch (NumberFormatException e) { return null; }
    }
}
