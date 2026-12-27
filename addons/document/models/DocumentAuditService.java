package jodoo.addons.document.models;

import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Append-only document audit trail for draft, review, publication and execution. */
public final class DocumentAuditService {
    public static final int MAX_DETAIL_LENGTH = 2000;
    private static final List<String> TRAIL_FIELDS = List.of(
            "action", "from_state", "to_state", "actor_uid", "detail",
            "ref_model", "ref_id", "recorded_at");

    private DocumentAuditService() {}

    /** Appends one immutable audit row through the system view of the caller Env. */
    public static int record(Env env, int documentId, String action, String fromState,
                             String toState, String refModel, int refId, String detail)
            throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (action == null || action.isBlank())
            throw new IllegalArgumentException("audit action is required");
        Env sys = env.sudo();
        List<Map<String, Object>> documents = sys.searchRead(DocumentDefs.DOCUMENT,
                Query.of().domain(List.of(List.of("id", "=", documentId))).limit(1), List.of());
        if (documents.isEmpty())
            throw new IllegalArgumentException("unknown document: #" + documentId);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("document_id", documentId);
        vals.put("action", action);
        if (fromState != null) vals.put("from_state", fromState);
        if (toState != null) vals.put("to_state", toState);
        vals.put("actor_uid", env.uid);
        vals.put("detail", truncate(detail));
        if (refModel != null && !refModel.isBlank()) vals.put("ref_model", refModel);
        if (refId > 0) vals.put("ref_id", refId);
        vals.put("recorded_at", Instant.now().toString());
        return sys.create(DocumentDefs.AUDIT, vals);
    }

    /** Returns the chronological audit rows of one readable document. */
    public static List<Map<String, Object>> trail(Env env, int documentId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (!DocumentAccessService.canRead(env, documentId, env.uid))
            throw new IllegalStateException("document audit trail is not readable");
        Env sys = env.sudo();
        List<Integer> ids = sys.search(DocumentDefs.AUDIT, Query.of().domain(
                List.of(List.of("document_id", "=", documentId))));
        Collections.sort(ids);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int id : ids) {
            List<Map<String, Object>> rows = sys.searchRead(DocumentDefs.AUDIT,
                    Query.of().domain(List.of(List.of("id", "=", id))).limit(1), TRAIL_FIELDS);
            if (rows.isEmpty()) continue;
            Map<String, Object> safe = new LinkedHashMap<>();
            safe.put("id", id);
            for (String field : TRAIL_FIELDS) safe.put(field, rows.get(0).get(field));
            out.add(safe);
        }
        return List.copyOf(out);
    }

    private static String truncate(String detail) {
        if (detail == null) return "";
        if (detail.length() <= MAX_DETAIL_LENGTH) return detail;
        return detail.substring(0, MAX_DETAIL_LENGTH);
    }
}
