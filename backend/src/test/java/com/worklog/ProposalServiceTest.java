package com.worklog;

import com.worklog.domain.ConflictException;
import com.worklog.domain.DomainException;
import com.worklog.domain.LedgerService;
import com.worklog.domain.Models;
import com.worklog.domain.ProposalValidator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProposalServiceTest extends IntegrationTestBase {
    private static Models.RawChange createChange(String title, String summary, Integer progress,
                                                 String basis, String evidence) {
        return new Models.RawChange("create", null, "2026-12-16", title, "登录改版",
                "in_progress", progress, basis, summary, evidence, null);
    }

    private static Models.RawCapture raw(Models.RawChange... changes) {
        return new Models.RawCapture("完成接口联调", List.of(changes));
    }

    @Test
    void acceptsVerbatimQuoteAndChinesePercentageExpression() {
        assertTrue(ProposalValidator.progressStatedIn("已经完成七成了", 70));
        assertTrue(ProposalValidator.progressStatedIn("大约 70% 吧", 70));
        assertFalse(ProposalValidator.progressStatedIn("七成左右", 60));
        Models.ValidatedCapture result = validator.validateCapture(
                raw(createChange("登录接口联调", "登录接口联调完成大半", 70, "stated", "登录接口联调完了七成")),
                "今天把登录接口联调完了七成", TODAY
        );
        assertEquals(1, result.changes().size());
        assertEquals(70, result.changes().get(0).progress());
        assertEquals("stated", result.changes().get(0).progressBasis());
    }

    @Test
    void downgradesClaimedStatedValueNotInQuoteToEstimate() {
        Models.ValidatedCapture result = validator.validateCapture(
                raw(createChange("登录接口联调", "推进了一些", 70, "stated", "继续推进登录接口联调")),
                "今天继续推进登录接口联调", TODAY
        );
        assertEquals("confirmed_estimate", result.changes().get(0).progressBasis());
    }

    @Test
    void rejectsQuoteThatDoesNotExistInNote() {
        DomainException error = assertThrows(DomainException.class, () ->
                validator.validateCapture(
                        raw(createChange("虚构事项", "编造的成果", null, null, "已经上线并交付客户")),
                        "今天只是看了一下代码", TODAY
                ));
        assertTrue(error.getMessage().contains("原话中不存在"));
    }

    @Test
    void rejectsFutureDatesUnknownTargetsAndOutOfRangeProgress() {
        Models.RawChange future = new Models.RawChange("create", null, "2026-12-18", "明天的事", null,
                "in_progress", null, null, "做", "登录接口联调完了七成", null);
        DomainException futureError = assertThrows(DomainException.class, () ->
                validator.validateCapture(raw(future), "今天把登录接口联调完了七成", TODAY));
        assertTrue(futureError.getMessage().contains("未来"));

        Models.RawChange unknown = new Models.RawChange("update", "not-a-real-id", "2026-12-16", null, null,
                "in_progress", 50, "estimate", "更新", "登录接口联调完了七成", null);
        assertThrows(DomainException.class, () ->
                validator.validateCapture(raw(unknown), "今天把登录接口联调完了七成", TODAY));

        Models.RawChange tooMuch = new Models.RawChange("create", null, "2026-12-16", "进度超界", null,
                "in_progress", 120, "estimate", "做", "登录接口联调完了七成", null);
        DomainException rangeError = assertThrows(DomainException.class, () ->
                validator.validateCapture(raw(tooMuch), "今天把登录接口联调完了七成", TODAY));
        assertTrue(rangeError.getMessage().contains("超出"));
    }

    @Test
    void writesConfirmedChangesLeavesIgnoredOutAndIsIdempotent() {
        Models.NoteView note = proposals.createNote(
                "登录接口联调差不多了，顺便把文档写了。", TODAY, null, recorded()
        );
        Models.RawChange first = new Models.RawChange("create", null, "2026-12-16", "登录接口联调", "登录改版",
                "in_progress", 70, "confirmed_estimate", "接口联调收尾中", "登录接口联调差不多了", null);
        Models.RawChange second = new Models.RawChange("create", null, "2026-12-16", "写接口文档", null,
                "in_progress", null, null, "写文档", "顺便把文档写了", null);
        Models.ProposalView completed = proposals.submitProposal(
                note.id(), raw(first, second), TODAY, "claude-code", recorded()
        );
        assertEquals("pending", completed.status());
        assertEquals("claude-code", completed.proposedBy());
        assertEquals(0, ledger.listItems(false).size());

        List<Map<String, Object>> selections = new ArrayList<>();
        for (Models.ProposedChange change : completed.changes()) {
            Map<String, Object> selection = new LinkedHashMap<>();
            selection.put("id", change.id());
            selection.put("accept", "登录接口联调".equals(change.title()));
            selection.put("progress_basis", "confirmed_estimate");
            selections.add(selection);
        }
        Models.ProposalView accepted = proposals.confirmProposal(
                completed.id(), selections, TODAY, recorded(), "web"
        );
        assertEquals("partially_applied", accepted.status());
        assertEquals("web", accepted.confirmedVia());
        assertEquals(1, ledger.listItems(false).size());
        Models.Item item = ledger.listItems(false).get(0);
        assertEquals(70, item.progress());
        assertEquals("confirmed_estimate", item.progressBasis());

        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(0.0, report.metrics().completionRate(), 0.0001);
        assertNull(report.metrics().avgStated());
        assertEquals(70.0, report.metrics().avgWithEstimates(), 0.0001);

        assertThrows(ConflictException.class, () ->
                proposals.confirmProposal(completed.id(), selections, TODAY, recorded(), "web"));
        assertEquals(1, ledger.listItems(false).size());
    }

    @Test
    void keepsRawNoteIdempotentWithClientRequestId() {
        Models.NoteView first = proposals.createNote("今天登录联调推进了一些", TODAY, "req-001", recorded());
        Models.NoteView second = proposals.createNote("今天登录联调推进了一些", TODAY, "req-001", recorded());
        assertEquals(first.id(), second.id());
        assertEquals(1, proposals.listNotes(30).size());
        assertNull(first.proposal());
        assertEquals(1, proposals.countPendingNotes());
    }

    @Test
    void inboxTracksPendingDiscardedAndAppliedNotes() {
        Models.NoteView note = proposals.createNote("今天登录接口联调完了七成", TODAY, null, recorded());
        assertEquals(1, proposals.countPendingNotes());
        Models.RawChange change = createChange("登录接口联调", "完成七成", 70, "stated", "登录接口联调完了七成");
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), raw(change), TODAY, "claude-code", recorded()
        );
        assertEquals("pending", proposal.status());
        assertEquals(0, proposals.countPendingNotes());
        assertEquals(1, proposals.countPendingProposals());
        assertEquals(1, proposals.listPending(30).size());

        Models.ProposalView retry = proposals.submitProposal(
                note.id(), raw(change), TODAY, "claude-code", recorded()
        );
        assertEquals(proposal.id(), retry.id());
        assertEquals(1, proposals.getNote(note.id()).proposal().attempt());

        proposals.discardProposal(proposal.id());
        assertEquals(1, proposals.countPendingNotes());
        Models.ProposalView revised = proposals.submitProposal(
                note.id(), raw(change), TODAY, "claude-code", recorded()
        );
        assertEquals(2, revised.attempt());
        assertEquals("pending", revised.status());

        List<Map<String, Object>> selections = new ArrayList<>();
        for (Models.ProposedChange item : revised.changes()) {
            Map<String, Object> selection = new LinkedHashMap<>();
            selection.put("id", item.id());
            selection.put("accept", true);
            selections.add(selection);
        }
        Models.ProposalView applied = proposals.confirmProposal(
                revised.id(), selections, TODAY, recorded(), "claude-code"
        );
        assertEquals("applied", applied.status());
        assertEquals("claude-code", applied.confirmedVia());
        assertEquals(0, proposals.countPendingNotes());
        assertThrows(ConflictException.class, () ->
                proposals.submitProposal(note.id(), raw(change), TODAY, "claude-code", recorded()));
    }

    @Test
    void emptyProposalIsAppliedWithoutCreatingItems() {
        Models.NoteView note = proposals.createNote("随便聊聊，今天有点累", TODAY, null, recorded());
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), new Models.RawCapture("没有需要记账的改动", List.of()),
                TODAY, "claude-code", recorded()
        );
        assertEquals("applied", proposal.status());
        assertEquals(0, proposal.changes().size());
        assertEquals(0, ledger.listItems(false).size());
        assertEquals(0, proposals.countPendingNotes());
    }

    @Test
    void partialConfirmationCanUpdateExistingItemWithinProposedFields() {
        Models.Item item = startItem("登录接口联调", "2026-12-15", "in_progress", 30);
        Models.NoteView note = proposals.createNote("登录接口联调推进到六成", TODAY, null, recorded());
        Models.RawChange update = new Models.RawChange("update", item.id(), "2026-12-16", null, null,
                null, 60, "stated", "推进到六成", "登录接口联调推进到六成", null);
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), raw(update), TODAY, "claude-code", recorded()
        );
        Models.ProposedChange change = proposal.changes().get(0);
        assertTrue(change.fields().contains("progress"));
        assertFalse(change.fields().contains("status"));
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("id", change.id());
        selection.put("accept", true);
        selection.put("status", "done"); // not in proposed fields; must be ignored for updates
        Models.ProposalView confirmed = proposals.confirmProposal(
                proposal.id(), List.of(selection), TODAY, recorded(), "claude-code"
        );
        assertEquals("applied", confirmed.status());
        Models.Item updated = ledger.resolveItem(item.id());
        assertEquals(60, updated.progress());
        assertEquals("in_progress", updated.status());
        assertEquals(60, updated.progress());
    }

    @Test
    void confirmationRejectsNewFieldsNotInTheOriginalProposal() {
        Models.Item item = startItem("登录接口联调", "2026-12-15");
        // Only status and summary are proposed; a title supplied at confirmation must not sneak in.
        Models.RawChange done = new Models.RawChange("update", item.id(), "2026-12-16", null, null,
                "in_progress", null, null, "继续推进", "登录接口联调", null);
        Models.NoteView note = proposals.createNote("登录接口联调继续推进", TODAY, null, recorded());
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), raw(done), TODAY, "claude-code", recorded()
        );
        Models.ProposedChange change = proposal.changes().get(0);
        assertFalse(change.fields().contains("title"));
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("id", change.id());
        selection.put("accept", true);
        selection.put("title", "偷偷改名");
        proposals.confirmProposal(proposal.id(), List.of(selection), TODAY, recorded(), "claude-code");
        assertEquals("登录接口联调", ledger.resolveItem(item.id()).title());
        assertEquals("in_progress", ledger.resolveItem(item.id()).status());
    }
}
