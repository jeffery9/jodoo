package jodoo.addons.document;

import jodoo.addons.document.models.DocumentAccessService;
import jodoo.addons.document.models.DocumentAuditService;
import jodoo.addons.document.models.DocumentDefs;
import jodoo.addons.document.models.DocumentService;
import jodoo.addons.document.models.DocumentWorkflowService;
import jodoo.addons.hr.models.HrDefs;
import jodoo.addons.hr.models.HrOrgService;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AttachmentService;
import jodoo.core.ir.AttachmentServing;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/document/tests/features/document_workflow.feature. */
public class DocumentWorkflowBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;
    private int companyId;
    private int groupId;
    private int unitSeq;
    private int employeeSeq;

    @Before
    public void setup() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.addAll(DocumentDefs.defs());
        defs.addAll(HrDefs.defs());
        mgr = RegistryPresets.withResModels(defs);
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        companyId = BddSupport.resCompany(env, "Alpha", currency);
        groupId = BddSupport.resGroup(env, "Internal User", null);
        // uid 1 is Odoo's SUPERUSER_ID; reserve it before creating test users.
        BddSupport.resUser(env, "admin", "Admin", companyId, List.of(groupId));
    }

    private Env as(int uid) { return new Env(mgr.current(), store, uid); }

    private int user(String login) throws Exception {
        int partner = env.create(ResDefs.RES_PARTNER, Map.of("name", login));
        int uid = BddSupport.resUser(env, login, login, companyId, List.of(groupId));
        env.write(ResDefs.RES_USERS, List.of(uid), Map.of("partner_id", partner));
        return uid;
    }

    private int unit(String name, Integer parentId) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("code", "UNIT-" + (++unitSeq));
        if (parentId != null) vals.put("parent_id", parentId);
        return HrOrgService.createUnit(env, vals);
    }

    private int member(int unitId, int uid, String role) throws Exception {
        return HrOrgService.hire(env, Map.of("name", "Employee " + uid,
                "employee_no", "EMP-" + (++employeeSeq), "user_id", uid),
                unitId, role, "document membership");
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private int draft(int ownerUid, int authorUnitId, String name) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("doc_number", "DOC-" + name);
        vals.put("security_level", "internal");
        vals.put("urgency", "urgent");
        vals.put("author_unit_id", authorUnitId);
        vals.put("access_scope", "unit");
        return DocumentWorkflowService.draft(as(ownerUid), vals, base64("draft content"),
                name + ".txt");
    }

    private List<Integer> reviews(int docId) {
        return env.search(DocumentDefs.REVIEW, Query.of().domain(
                List.of(List.of("document_id", "=", docId))));
    }

    private int reviewFor(int docId, int reviewerUid) {
        List<Integer> ids = env.search(DocumentDefs.REVIEW, Query.of().domain(List.of(
                List.of("document_id", "=", docId), List.of("reviewer_id", "=", reviewerUid))));
        return ids.isEmpty() ? 0 : ids.get(ids.size() - 1);
    }

    private int intOf(Object value) { return ((Number) value).intValue(); }

    @Test("Given organization units and users in the document runtime; when an owner drafts an official document with content; then the document is official in draft workflow state with its version and derived metadata and the audit trail records the draft and the initial version with the owner actor")
    public void draftingStoresInitialVersionAndAuditTrace() throws Exception {
        int hq = unit("HQ", null);
        int deptA = unit("Dept A", hq);
        int alice = user("alice");
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "Notice 2026-1");
        vals.put("doc_number", "DOC-2026-001");
        vals.put("security_level", "internal");
        vals.put("urgency", "urgent");
        vals.put("author_unit_id", deptA);
        vals.put("access_scope", "unit");
        byte[] content = "Official notice v1".getBytes(StandardCharsets.UTF_8);
        int docId = DocumentWorkflowService.draft(as(alice), vals,
                Base64.getEncoder().encodeToString(content), "notice.txt");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "doc_type"), "official");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "draft");
        eq(intOf(env.read(DocumentDefs.DOCUMENT, docId, "owner_id")), alice);
        eq(intOf(env.read(DocumentDefs.DOCUMENT, docId, "author_unit_id")), deptA);
        eq(env.read(DocumentDefs.DOCUMENT, docId, "doc_number"), "DOC-2026-001");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "version_no"), 1);
        eq(env.read(DocumentDefs.DOCUMENT, docId, "checksum"), AttachmentService.checksum(content));
        eq(env.read(DocumentDefs.DOCUMENT, docId, "mimetype"), "text/plain");

        List<Map<String, Object>> trail = DocumentAuditService.trail(env, docId);
        eq(trail.size(), 2);
        eq(trail.get(0).get("action"), "drafted");
        eq(intOf(trail.get(0).get("actor_uid")), alice);
        eq(trail.get(0).get("to_state"), "draft");
        eq(trail.get(1).get("action"), "version_added");
        eq(intOf(trail.get(1).get("actor_uid")), alice);
    }

    @Test("Given a drafted official document and two reviewers; when the owner submits the document for review and both reviewers approve; then one pending review row per reviewer is created in round one, the workbook stays reviewing after the first approval and becomes approved after the second, and each decision and the final approval are audited")
    public void reviewSubmissionAndAllApprovalsCompleteRound() throws Exception {
        int hq = unit("HQ", null);
        int deptA = unit("Dept A", hq);
        int alice = user("alice");
        int bob = user("bob");
        int carol = user("carol");
        int dave = user("dave");
        int docId = draft(alice, deptA, "Reviewable");

        throwsOf(IllegalStateException.class, () -> DocumentWorkflowService.submitReview(
                as(alice), docId, List.of()));
        List<Integer> created = DocumentWorkflowService.submitReview(as(alice), docId,
                List.of(bob, carol));
        eq(created.size(), 2);
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "reviewing");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "review_round"), 1);
        for (int rid : created) {
            eq(env.read(DocumentDefs.REVIEW, rid, "state"), "pending");
            eq(env.read(DocumentDefs.REVIEW, rid, "round"), 1);
            eq(intOf(env.read(DocumentDefs.REVIEW, rid, "document_id")), docId);
        }
        int bobReview = reviewFor(docId, bob);
        int carolReview = reviewFor(docId, carol);
        isTrue(bobReview > 0 && carolReview > 0, "review rows must link reviewers");

        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.decideReview(as(dave), bobReview, true, "forged"));
        eq(env.read(DocumentDefs.REVIEW, bobReview, "state"), "pending");

        DocumentWorkflowService.decideReview(as(bob), bobReview, true, "Looks good");
        eq(env.read(DocumentDefs.REVIEW, bobReview, "state"), "approved");
        eq(env.read(DocumentDefs.REVIEW, bobReview, "opinion"), "Looks good");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "reviewing");
        eq(env.read(DocumentDefs.REVIEW, carolReview, "state"), "pending");

        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.decideReview(as(bob), bobReview, true, "again"));
        DocumentWorkflowService.decideReview(as(carol), carolReview, true, "Approved");
        eq(env.read(DocumentDefs.REVIEW, carolReview, "state"), "approved");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "approved");

        List<String> actions = new ArrayList<>();
        for (Map<String, Object> row : DocumentAuditService.trail(env, docId))
            actions.add(String.valueOf(row.get("action")));
        isTrue(actions.contains("submitted"), "submission must be audited");
        eq((int) actions.stream().filter("review_approved"::equals).count(), 2);
    }

    @Test("Given a drafted official document submitted to a reviewer; when the reviewer rejects with an opinion and the owner submits a new version to a new round; then the rejected review keeps its opinion and the document enters rejected state, the new round creates a fresh pending review and approving it completes the document, and the audit trail keeps both the rejection and the later approval")
    public void rejectedReviewStartsNewRoundAndKeepsHistory() throws Exception {
        int hq = unit("HQ", null);
        int deptA = unit("Dept A", hq);
        int alice = user("alice");
        int bob = user("bob");
        int docId = draft(alice, deptA, "Corrected");
        int firstReview = DocumentWorkflowService.submitReview(as(alice), docId, List.of(bob)).get(0);
        DocumentWorkflowService.decideReview(as(bob), firstReview, false, "Needs correction");
        eq(env.read(DocumentDefs.REVIEW, firstReview, "state"), "rejected");
        eq(env.read(DocumentDefs.REVIEW, firstReview, "opinion"), "Needs correction");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "rejected");

        DocumentService.addVersion(as(alice), List.of(docId), base64("corrected content"),
                "corrected-v2.txt", "fix");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "version_no"), 2);
        List<Integer> secondRound = DocumentWorkflowService.submitReview(as(alice), docId,
                List.of(bob));
        eq(secondRound.size(), 1);
        int secondReview = secondRound.get(0);
        isFalse(secondReview == firstReview, "a new round must create a fresh review row");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "review_round"), 2);
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "reviewing");
        eq(env.read(DocumentDefs.REVIEW, secondReview, "round"), 2);
        eq(env.read(DocumentDefs.REVIEW, secondReview, "state"), "pending");
        eq(env.read(DocumentDefs.REVIEW, firstReview, "state"), "rejected");
        eq(env.read(DocumentDefs.REVIEW, firstReview, "opinion"), "Needs correction");

        DocumentWorkflowService.decideReview(as(bob), secondReview, true, "Fixed");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "approved");
        eq(reviews(docId).size(), 2);

        List<String> actions = new ArrayList<>();
        for (Map<String, Object> row : DocumentAuditService.trail(env, docId))
            actions.add(String.valueOf(row.get("action")));
        isTrue(actions.contains("review_rejected"), "rejection must be audited");
        isTrue(actions.contains("review_approved"), "approval must be audited");
        eq((int) actions.stream().filter("submitted"::equals).count(), 2);
    }

    @Test("Given an approved official document and two hr organization units; when the owner publishes it to both units and then attempts invalid publications; then one pending distribution row per unit is created and the document becomes published with today's date, republishing, publishing without units, publishing to unknown or archived units and publishing an unapproved document are rejected, and publication and each unit distribution are audited")
    public void publishDistributesToUnitsAndRejectsInvalidAttempts() throws Exception {
        int hq = unit("HQ", null);
        int deptA = unit("Dept A", hq);
        int deptB = unit("Dept B", hq);
        int alice = user("alice");
        int bob = user("bob");
        int carol = user("carol");
        int docId = draft(alice, deptA, "Publishing");

        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.publish(as(alice), docId, List.of(deptA)));
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "draft");

        int review = DocumentWorkflowService.submitReview(as(alice), docId, List.of(bob)).get(0);
        DocumentWorkflowService.decideReview(as(bob), review, true, "ok");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "approved");

        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.publish(as(carol), docId, List.of(deptB)));
        throwsOf(IllegalArgumentException.class,
                () -> DocumentWorkflowService.publish(as(alice), docId, List.of()));
        throwsOf(IllegalArgumentException.class,
                () -> DocumentWorkflowService.publish(as(alice), docId, List.of(999999)));
        int archivedUnit = unit("Archived Unit", hq);
        HrOrgService.archiveUnit(env, archivedUnit);
        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.publish(as(alice), docId, List.of(archivedUnit)));
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "approved");

        List<Integer> distributions = DocumentWorkflowService.publish(as(alice), docId,
                List.of(deptA, deptB));
        eq(distributions.size(), 2);
        eq(env.read(DocumentDefs.DOCUMENT, docId, "workflow_state"), "published");
        eq(env.read(DocumentDefs.DOCUMENT, docId, "published_on"), LocalDate.now().toString());
        Set<Integer> units = new LinkedHashSet<>();
        for (int dist : distributions) {
            eq(env.read(DocumentDefs.DISTRIBUTION, dist, "state"), "pending");
            eq(intOf(env.read(DocumentDefs.DISTRIBUTION, dist, "document_id")), docId);
            units.add(intOf(env.read(DocumentDefs.DISTRIBUTION, dist, "unit_id")));
        }
        eq(units, Set.of(deptA, deptB));

        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.publish(as(alice), docId, List.of(deptA)));

        List<String> actions = new ArrayList<>();
        for (Map<String, Object> row : DocumentAuditService.trail(env, docId))
            actions.add(String.valueOf(row.get("action")));
        eq((int) actions.stream().filter("published"::equals).count(), 1);
        eq((int) actions.stream().filter("distributed"::equals).count(), 2);
    }

    @Test("Given a published document distributed to a department; when a member of that department receives, executes and completes the distribution; then the distribution advances pending, received, executing and completed with notes, each transition is audited with the member actor, and an outsider or an invalid transition is rejected without changing state")
    public void distributionExecutesThroughUnitMembership() throws Exception {
        int hq = unit("HQ", null);
        int deptA = unit("Dept A", hq);
        int deptB = unit("Dept B", hq);
        int alice = user("alice");
        int bob = user("bob");
        int carol = user("carol");
        int dave = user("dave");
        member(deptA, alice, "manager");
        member(deptB, bob, "manager");
        int docId = draft(alice, deptA, "Executed");
        int review = DocumentWorkflowService.submitReview(as(alice), docId, List.of(carol)).get(0);
        DocumentWorkflowService.decideReview(as(carol), review, true, "ok");
        int dist = DocumentWorkflowService.publish(as(alice), docId, List.of(deptB)).get(0);
        eq(env.read(DocumentDefs.DISTRIBUTION, dist, "state"), "pending");

        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.transitionDistribution(
                        as(dave), dist, "received", "not mine"));
        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.transitionDistribution(
                        as(alice), dist, "received", "wrong unit"));
        eq(env.read(DocumentDefs.DISTRIBUTION, dist, "state"), "pending");

        isTrue(jodoo.core.expr.Values.bool(as(bob).invoke(DocumentDefs.DISTRIBUTION,
                List.of(dist), "action_receive", "received by dept")));
        eq(env.read(DocumentDefs.DISTRIBUTION, dist, "state"), "received");
        eq(env.read(DocumentDefs.DISTRIBUTION, dist, "note"), "received by dept");

        throwsOf(IllegalStateException.class,
                () -> DocumentWorkflowService.transitionDistribution(
                        as(bob), dist, "completed", "skip"));
        eq(env.read(DocumentDefs.DISTRIBUTION, dist, "state"), "received");

        isTrue(jodoo.core.expr.Values.bool(as(bob).invoke(DocumentDefs.DISTRIBUTION,
                List.of(dist), "action_execute", "started")));
        eq(env.read(DocumentDefs.DISTRIBUTION, dist, "state"), "executing");
        isTrue(jodoo.core.expr.Values.bool(as(bob).invoke(DocumentDefs.DISTRIBUTION,
                List.of(dist), "action_complete", "done")));
        eq(env.read(DocumentDefs.DISTRIBUTION, dist, "state"), "completed");

        List<Map<String, Object>> trail = DocumentAuditService.trail(env, docId);
        Set<String> actions = new LinkedHashSet<>();
        for (Map<String, Object> row : trail) actions.add(String.valueOf(row.get("action")));
        isTrue(actions.contains("distribution_received"));
        isTrue(actions.contains("distribution_executing"));
        isTrue(actions.contains("distribution_completed"));
        for (Map<String, Object> row : trail) {
            if (String.valueOf(row.get("action")).startsWith("distribution_"))
                eq(intOf(row.get("actor_uid")), bob);
        }
    }

    @Test("Given a document owned by an hr unit member with unit scope and descendant and sibling hr organization units; when the owner changes scope, grants and revokes access and resolves a share token for several users; then unit scope reaches the author unit descendants but not sibling units, explicit user or unit grants and restricted/private/public scopes determine read access over hr.org.unit, and share token resolution obeys the same access checks")
    public void accessScopeControlsDocumentAndShareVisibility() throws Exception {
        int hq = unit("HQ", null);
        int deptA = unit("Dept A", hq);
        int teamA1 = unit("Team A1", deptA);
        int deptB = unit("Dept B", hq);
        int alice = user("alice");
        int bob = user("bob");
        int carol = user("carol");
        int dave = user("dave");
        member(deptA, alice, "manager");
        member(teamA1, bob, "member");
        member(deptB, carol, "member");
        isTrue(env.reg.model("document.org.unit") == null,
                "document must not define its own org unit model");
        isTrue(env.reg.model("document.org.member") == null,
                "document must not define its own org membership model");
        eq(HrOrgService.unitPath(env, teamA1), List.of("HQ", "Dept A", "Team A1"));
        int docId = draft(alice, deptA, "Scoped");

        isTrue(DocumentAccessService.canRead(env, docId, alice));
        isTrue(DocumentAccessService.canRead(env, docId, bob));
        isFalse(DocumentAccessService.canRead(env, docId, carol));
        isFalse(DocumentAccessService.canRead(env, docId, dave));
        isTrue(DocumentAccessService.canRead(env, docId, Env.SUPERUSER_ID));

        int grantCarol = DocumentAccessService.grantAccess(as(alice), docId, deptB, 0, "read");
        isTrue(DocumentAccessService.canRead(env, docId, carol));
        DocumentAccessService.setScope(as(alice), docId, "restricted");
        isFalse(DocumentAccessService.canRead(env, docId, bob));
        isTrue(DocumentAccessService.canRead(env, docId, alice));
        isTrue(DocumentAccessService.canRead(env, docId, carol));
        isFalse(DocumentAccessService.canRead(env, docId, dave));

        int grantBob = DocumentAccessService.grantAccess(as(alice), docId, 0, bob, "execute");
        isTrue(DocumentAccessService.canRead(env, docId, bob));
        isTrue(DocumentAccessService.canExecute(env, docId, bob));
        isFalse(DocumentAccessService.canExecute(env, docId, dave));
        throwsOf(IllegalStateException.class,
                () -> DocumentAccessService.setScope(as(carol), docId, "public"));
        eq(env.read(DocumentDefs.DOCUMENT, docId, "access_scope"), "restricted");

        DocumentAccessService.revokeAccess(as(alice), grantCarol);
        isFalse(DocumentAccessService.canRead(env, docId, carol));
        DocumentAccessService.setScope(as(alice), docId, "public");
        isTrue(DocumentAccessService.canRead(env, docId, dave));
        DocumentAccessService.setScope(as(alice), docId, "private");
        isFalse(DocumentAccessService.canRead(env, docId, dave));
        isTrue(DocumentAccessService.canRead(env, docId, alice));

        int share = DocumentService.createShare(as(alice), List.of(docId),
                LocalDate.now().plusDays(1).toString());
        String token = String.valueOf(env.read(DocumentDefs.SHARE, share, "token"));
        eq(DocumentService.resolveShare(as(alice), token), docId);
        eq(DocumentService.resolveShare(as(bob), token), docId);
        eq(DocumentService.resolveShare(as(carol), token), 0);
        eq(DocumentService.resolveShare(as(dave), token), 0);

        List<String> actions = new ArrayList<>();
        for (Map<String, Object> row : DocumentAuditService.trail(env, docId))
            actions.add(String.valueOf(row.get("action")));
        isTrue(actions.contains("scope_changed"));
        isTrue(actions.stream().filter("access_granted"::equals).count() >= 2);
        isTrue(actions.contains("access_revoked"));
    }

    @Test("Given a drafted official document and an uploaded attachment with an access token; when the owner links the attachment to the document and resolves its token; then the link and token resolution return the original bytes and linking the attachment is audited on the document")
    public void attachmentUploadShareAndLinkRemainAvailable() throws Exception {
        int hq = unit("HQ", null);
        int deptA = unit("Dept A", hq);
        int alice = user("alice");
        int docId = draft(alice, deptA, "With attachment");
        byte[] bytes = "attachment payload".getBytes(StandardCharsets.UTF_8);
        int attachmentId = AttachmentService.validateAndCreate(env, Map.of(
                "name", "annex.txt",
                "res_model", DocumentDefs.DOCUMENT,
                "res_id", docId,
                "datas", Base64.getEncoder().encodeToString(bytes)));
        DocumentService.linkAttachment(as(alice), docId, attachmentId);
        Map<Integer, String> tokens = AttachmentService.generateAccessTokens(env, List.of(attachmentId));
        String token = tokens.get(attachmentId);
        isFalse(token == null || token.isBlank(), "attachment access token must exist");
        AttachmentServing.Content content = AttachmentServing.resolve(env, 0, null,
                attachmentId, token, null);
        isTrue(java.util.Arrays.equals(content.bytes(), bytes), "served bytes must match upload");
        eq(content.mimetype(), "text/plain");

        List<Integer> links = env.search(DocumentDefs.ATTACHMENT, Query.of().domain(
                List.of(List.of("document_id", "=", docId),
                        List.of("attachment_id", "=", attachmentId))));
        eq(links.size(), 1);
        eq(env.read(DocumentDefs.ATTACHMENT, links.get(0), "name"), "annex.txt");
        int again = DocumentService.linkAttachment(as(alice), docId, attachmentId);
        eq(again, links.get(0));
        eq(env.search(DocumentDefs.ATTACHMENT, Query.of().domain(
                List.of(List.of("document_id", "=", docId)))).size(), 1);

        List<String> actions = new ArrayList<>();
        for (Map<String, Object> row : DocumentAuditService.trail(env, docId))
            actions.add(String.valueOf(row.get("action")));
        isTrue(actions.contains("attachment_linked"), "attachment link must be audited");
    }
}
