package jodoo.addons.document.models;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Official document drafting, review, publication and distribution workflow. */
public final class DocumentWorkflowService {
    public static final int MAX_REVIEWERS = 32;
    public static final int MAX_UNITS = 64;
    public static final int MAX_OPINION_LENGTH = 4096;
    public static final int MAX_NOTE_LENGTH = 2000;

    private DocumentWorkflowService() {}

    /** Drafts a new official document and optionally adds its first content version. */
    public static int draft(Env env, Map<String, Object> vals, Object content, Object fileName)
            throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (vals == null) throw new IllegalArgumentException("document values are required");
        Map<String, Object> clean = new LinkedHashMap<>(vals);
        for (String derived : List.of("version_no", "checksum", "file_size", "mimetype",
                "review_round", "published_on"))
            clean.remove(derived);
        clean.put("doc_type", "official");
        clean.put("workflow_state", "draft");
        if (env.uid > 0) clean.put("owner_id", env.uid);
        if (!clean.containsKey("access_scope")) clean.put("access_scope", "private");
        Object authorUnit = clean.get("author_unit_id");
        if (authorUnit != null && intOf(authorUnit, 0) > 0)
            DocumentAccessService.load(env, DocumentDefs.ORG_UNIT, intOf(authorUnit, 0));
        return env.inTransaction(() -> {
            int documentId = env.create(DocumentDefs.DOCUMENT, clean);
            DocumentAuditService.record(env, documentId, "drafted", null, "draft",
                    DocumentDefs.DOCUMENT, documentId,
                    str(clean.get("doc_number")) + " " + str(clean.get("name")));
            if (content != null)
                DocumentService.addVersion(env, List.of(documentId), content, fileName, "draft");
            return documentId;
        });
    }

    /** Opens a new review round for a draft or rejected document. */
    public static List<Integer> submitReview(Env env, int documentId, Object reviewerIds)
            throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> document = DocumentAccessService.load(env, DocumentDefs.DOCUMENT,
                documentId);
        String state = str(document.get("workflow_state"));
        if (!"draft".equals(state) && !"rejected".equals(state))
            throw new IllegalStateException("document is not awaiting review submission");
        if ("archived".equals(str(document.get("state"))))
            throw new IllegalStateException("archived document cannot be submitted");
        if (!canManage(env, document, env.uid))
            throw new IllegalStateException("not allowed to submit document for review");
        if (intOf(document.get("version_no"), 0) <= 0)
            throw new IllegalStateException("document requires a version before review");
        List<Integer> reviewers = distinctIds(reviewerIds);
        if (reviewers.isEmpty())
            throw new IllegalStateException("reviewers are required");
        if (reviewers.size() > MAX_REVIEWERS)
            throw new IllegalArgumentException("too many reviewers");
        for (int reviewer : reviewers) {
            if (reviewer <= 0) throw new IllegalArgumentException("invalid reviewer id");
            DocumentAccessService.load(env, "res.users", reviewer);
        }
        int versionNo = intOf(document.get("version_no"), 0);
        int versionId = currentVersionId(env, documentId, versionNo);
        int nextRound = intOf(document.get("review_round"), 0) + 1;
        List<Integer> ids = env.inTransaction(() -> {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("workflow_state", "reviewing");
            patch.put("review_round", nextRound);
            env.write(DocumentDefs.DOCUMENT, List.of(documentId), patch);
            List<Integer> created = new ArrayList<>();
            for (int reviewer : reviewers) {
                Map<String, Object> vals = new LinkedHashMap<>();
                vals.put("document_id", documentId);
                vals.put("reviewer_id", reviewer);
                if (versionId > 0) vals.put("version_id", versionId);
                vals.put("round", nextRound);
                vals.put("state", "pending");
                created.add(env.create(DocumentDefs.REVIEW, vals));
            }
            DocumentAuditService.record(env, documentId, "submitted", state, "reviewing",
                    DocumentDefs.DOCUMENT, documentId,
                    "round " + nextRound + " reviewers=" + reviewers);
            return created;
        });
        return List.copyOf(ids);
    }

    /** Records one reviewer decision and advances the document workflow state. */
    public static boolean decideReview(Env env, int reviewId, boolean approve, Object opinion)
            throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> review = DocumentAccessService.load(env, DocumentDefs.REVIEW, reviewId);
        if (!"pending".equals(str(review.get("state"))))
            throw new IllegalStateException("review is already decided");
        int reviewer = intOf(review.get("reviewer_id"), 0);
        if (env.uid != Env.SUPERUSER_ID && env.uid != reviewer)
            throw new IllegalStateException("only the assigned reviewer can decide");
        String opinionText = opinion == null ? "" : String.valueOf(opinion);
        if (opinionText.length() > MAX_OPINION_LENGTH)
            throw new IllegalArgumentException("review opinion is too long");
        int documentId = intOf(review.get("document_id"), 0);
        Map<String, Object> document = DocumentAccessService.load(env, DocumentDefs.DOCUMENT,
                documentId);
        if (!"reviewing".equals(str(document.get("workflow_state"))))
            throw new IllegalStateException("document is not under review");
        if ("archived".equals(str(document.get("state"))))
            throw new IllegalStateException("archived document cannot be reviewed");
        int round = intOf(review.get("round"), 0);
        String fromState = str(document.get("workflow_state"));
        String newReviewState = approve ? "approved" : "rejected";
        String action = approve ? "review_approved" : "review_rejected";
        String detail = opinionText.isBlank() ? newReviewState : opinionText;
        return env.inTransaction(() -> {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("state", newReviewState);
            patch.put("opinion", opinionText);
            patch.put("decided_on", LocalDate.now().toString());
            env.write(DocumentDefs.REVIEW, List.of(reviewId), patch);
            if (!approve) {
                env.write(DocumentDefs.DOCUMENT, List.of(documentId),
                        Map.of("workflow_state", "rejected"));
                DocumentAuditService.record(env, documentId, action, fromState, "rejected",
                        DocumentDefs.REVIEW, reviewId, detail);
            } else {
                long pending = env.search(DocumentDefs.REVIEW, Query.of().domain(List.of(
                        List.of("document_id", "=", documentId),
                        List.of("round", "=", round),
                        List.of("state", "=", "pending")))).size();
                if (pending == 0) {
                    env.write(DocumentDefs.DOCUMENT, List.of(documentId),
                            Map.of("workflow_state", "approved"));
                    DocumentAuditService.record(env, documentId, action, fromState, "approved",
                            DocumentDefs.REVIEW, reviewId, detail);
                } else {
                    DocumentAuditService.record(env, documentId, action, fromState, fromState,
                            DocumentDefs.REVIEW, reviewId, detail);
                }
            }
            return true;
        });
    }

    /** Publishes an approved document and distributes it to the selected organization units. */
    public static List<Integer> publish(Env env, int documentId, Object unitIds) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> document = DocumentAccessService.load(env, DocumentDefs.DOCUMENT,
                documentId);
        if (!"approved".equals(str(document.get("workflow_state"))))
            throw new IllegalStateException("only approved documents can be published");
        if ("archived".equals(str(document.get("state"))))
            throw new IllegalStateException("archived document cannot be published");
        if (!canManage(env, document, env.uid))
            throw new IllegalStateException("not allowed to publish document");
        List<Integer> units = distinctIds(unitIds);
        if (units.isEmpty())
            throw new IllegalArgumentException("distribution units are required");
        if (units.size() > MAX_UNITS)
            throw new IllegalArgumentException("too many distribution units");
        for (int unit : units) {
            if (unit <= 0) throw new IllegalArgumentException("invalid distribution unit id");
            Map<String, Object> unitRow = DocumentAccessService.load(env,
                    DocumentDefs.ORG_UNIT, unit);
            if (!Values.bool(unitRow.get("active")))
                throw new IllegalStateException("distribution unit is not active");
        }
        String today = LocalDate.now().toString();
        return env.inTransaction(() -> {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("workflow_state", "published");
            patch.put("published_on", today);
            env.write(DocumentDefs.DOCUMENT, List.of(documentId), patch);
            DocumentAuditService.record(env, documentId, "published", "approved", "published",
                    DocumentDefs.DOCUMENT, documentId, "units=" + units);
            List<Integer> distributions = new ArrayList<>();
            for (int unit : units) {
                Map<String, Object> vals = new LinkedHashMap<>();
                vals.put("document_id", documentId);
                vals.put("unit_id", unit);
                vals.put("state", "pending");
                int distributionId = env.create(DocumentDefs.DISTRIBUTION, vals);
                distributions.add(distributionId);
                DocumentAuditService.record(env, documentId, "distributed", "published",
                        "published", DocumentDefs.DISTRIBUTION, distributionId,
                        "unit=" + unit);
            }
            return distributions;
        });
    }

    /** Advances one unit distribution through pending -> received -> executing -> completed. */
    public static boolean transitionDistribution(Env env, int distributionId, String target,
                                                 Object note) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (!List.of("received", "executing", "completed").contains(target))
            throw new IllegalArgumentException("unsupported distribution target: " + target);
        Map<String, Object> distribution = DocumentAccessService.load(env,
                DocumentDefs.DISTRIBUTION, distributionId);
        int documentId = intOf(distribution.get("document_id"), 0);
        Map<String, Object> document = DocumentAccessService.load(env, DocumentDefs.DOCUMENT,
                documentId);
        if ("archived".equals(str(document.get("state"))))
            throw new IllegalStateException("archived document distribution cannot change");
        int unitId = intOf(distribution.get("unit_id"), 0);
        if (!DocumentAccessService.userInUnit(env, unitId, env.uid))
            throw new IllegalStateException("only target unit members can act on distribution");
        String current = str(distribution.get("state"));
        boolean valid = ("pending".equals(current) && "received".equals(target))
                || ("received".equals(current) && "executing".equals(target))
                || ("executing".equals(current) && "completed".equals(target));
        if (!valid)
            throw new IllegalStateException("invalid distribution transition: "
                    + current + " -> " + target);
        String noteText = note == null ? "" : String.valueOf(note);
        if (noteText.length() > MAX_NOTE_LENGTH)
            throw new IllegalArgumentException("distribution note is too long");
        String action = "distribution_" + target;
        return env.inTransaction(() -> {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("state", target);
            patch.put("note", noteText);
            patch.put("updated_at", LocalDate.now().toString());
            env.write(DocumentDefs.DISTRIBUTION, List.of(distributionId), patch);
            DocumentAuditService.record(env, documentId, action, current, target,
                    DocumentDefs.DISTRIBUTION, distributionId,
                    noteText.isBlank() ? "unit=" + unitId : noteText);
            return true;
        });
    }

    private static boolean canManage(Env env, Map<String, Object> document, int uid)
            throws Exception {
        if (uid == Env.SUPERUSER_ID) return true;
        int owner = intOf(document.get("owner_id"), 0);
        if (owner > 0 && owner == uid) return true;
        int authorUnit = intOf(document.get("author_unit_id"), 0);
        return authorUnit > 0 && DocumentAccessService.userInUnit(env, authorUnit, uid);
    }

    private static int currentVersionId(Env env, int documentId, int versionNo) throws Exception {
        List<Integer> ids = env.search(DocumentDefs.VERSION, Query.of().domain(List.of(
                List.of("document_id", "=", documentId),
                List.of("version_no", "=", versionNo))).limit(1));
        return ids.isEmpty() ? 0 : ids.get(0);
    }

    private static List<Integer> distinctIds(Object raw) {
        List<Integer> ids = Values.idsOf(raw);
        LinkedHashSet<Integer> distinct = new LinkedHashSet<>();
        for (int id : ids) if (id > 0) distinct.add(id);
        return List.copyOf(distinct);
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
