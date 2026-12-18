package com.worklog.web;

import com.worklog.domain.DomainException;
import com.worklog.domain.LedgerService;
import com.worklog.domain.Models;
import com.worklog.domain.ProposalService;
import com.worklog.domain.ProposalValidator;
import com.worklog.domain.ReminderService;
import com.worklog.domain.ReportService;
import com.worklog.domain.ReportSkillService;
import com.worklog.domain.TimeService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/agent")
public class AgentController {
    private final LedgerService ledger;
    private final ProposalService proposals;
    private final ProposalValidator validator;
    private final ReportService reports;
    private final ReportSkillService reportSkills;
    private final ReminderService reminders;
    private final TimeService time;

    public AgentController(LedgerService ledger, ProposalService proposals, ProposalValidator validator,
                           ReportService reports, ReportSkillService reportSkills, ReminderService reminders,
                           TimeService time) {
        this.ledger = ledger;
        this.proposals = proposals;
        this.validator = validator;
        this.reports = reports;
        this.reportSkills = reportSkills;
        this.reminders = reminders;
        this.time = time;
    }

    @GetMapping("/inbox")
    public Map<String, Object> inbox(@RequestParam(name = "limit", required = false) String limit) {
        return ApiMaps.of("notes", proposals.listInbox(WebController.parseLimit(limit, 30)));
    }

    @GetMapping("/pending-proposals")
    public Map<String, Object> pendingProposals(@RequestParam(name = "limit", required = false) String limit) {
        return ApiMaps.of("notes", proposals.listPending(WebController.parseLimit(limit, 30)));
    }

    @PostMapping("/notes")
    public ResponseEntity<Map<String, Object>> createNote(@RequestBody ApiRequests.NoteRequest body) {
        Models.NoteView note = proposals.createNote(body.text(), time.today(), body.clientRequestId(), null);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiMaps.of("note", note));
    }

    @GetMapping("/notes/{id}")
    public Map<String, Object> getNote(@PathVariable String id) {
        return ApiMaps.of("note", proposals.getNote(id));
    }

    @GetMapping("/notes")
    public Models.NoteRangeResult listNotes(@RequestParam(name = "start", required = false) String start,
                                            @RequestParam(name = "end", required = false) String end,
                                            @RequestParam(name = "limit", required = false) String limit,
                                            @RequestParam(name = "after_id", required = false) String afterId,
                                            @RequestParam(name = "include_ignored", required = false) String includeIgnored) {
        if (start == null || start.isBlank() || end == null || end.isBlank()) {
            throw new DomainException("需要同时提供 start 和 end（YYYY-MM-DD）");
        }
        boolean include = "1".equals(includeIgnored) || "true".equalsIgnoreCase(includeIgnored);
        return proposals.listNotesInRange(start.trim(), end.trim(),
                WebController.parseLimit(limit, 100), afterId, include);
    }

    @GetMapping("/notes/search")
    public Models.NoteSearchResult searchNotes(@RequestParam(name = "q", required = false) String query,
                                               @RequestParam(name = "limit", required = false) String limit) {
        return proposals.searchNotes(query, WebController.parseLimit(limit, 20));
    }

    @PostMapping("/notes/{id}/ignore")
    public Map<String, Object> ignoreNote(@PathVariable String id) {
        return ApiMaps.of("note", proposals.ignoreNote(id));
    }

    @PostMapping("/notes/{id}/unignore")
    public Map<String, Object> unignoreNote(@PathVariable String id) {
        return ApiMaps.of("note", proposals.unignoreNote(id));
    }

    @GetMapping("/stale")
    public Models.StaleResult staleItems(@RequestParam(name = "days", required = false) String days,
                                         @RequestParam(name = "limit", required = false) String limit,
                                         @RequestParam(name = "as_of", required = false) String asOf) {
        int parsedLimit = Math.max(1, Math.min(WebController.parseLimit(limit, 20), 50));
        String date = asOf == null || asOf.isBlank() ? null : asOf.trim();
        if (date != null && !TimeService.isDateString(date)) {
            throw new DomainException("日期格式应为 YYYY-MM-DD");
        }
        if (date != null) {
            return ledger.listStaleItemsAsOf(WebController.parseDays(days), parsedLimit, date);
        }
        return ledger.listStaleItems(WebController.parseDays(days), parsedLimit, time.today());
    }

    @GetMapping("/items/search")
    public Models.SearchResult searchItems(@RequestParam(name = "q", required = false) String query,
                                           @RequestParam(name = "limit", required = false) String limit) {
        int parsed = WebController.parseLimit(limit, 12);
        return validator.search(query == null ? "" : query, parsed);
    }

    @GetMapping("/items")
    public Models.ItemsAsOf items(@RequestParam(name = "as_of", required = false) String asOf) {
        String date = asOf == null || asOf.isBlank() ? null : asOf.trim();
        if (date != null && !TimeService.isDateString(date)) {
            throw new DomainException("日期格式应为 YYYY-MM-DD");
        }
        return ledger.listItemsAsOf(date);
    }

    @GetMapping("/items/{id}")
    public Models.TimelineView getItem(@PathVariable String id,
                                       @RequestParam(name = "limit", required = false) String limit,
                                       @RequestParam(name = "before_id", required = false) String beforeId) {
        return ledger.getTimelinePage(id, WebController.parseOptionalInt(limit), WebController.parseOptionalLong(beforeId));
    }

    @PostMapping("/notes/{noteId}/proposals")
    public Map<String, Object> submitProposal(@PathVariable String noteId,
                                              @RequestBody Models.RawCapture body) {
        Models.ProposalView proposal = proposals.submitProposal(
                noteId, body, time.today(), "claude-code", null
        );
        return ApiMaps.of("proposal", proposal);
    }

    @GetMapping("/proposals/{id}")
    public Map<String, Object> getProposal(@PathVariable String id) {
        return ApiMaps.of("proposal", proposals.getProposal(id));
    }

    @PostMapping("/proposals/{id}/confirm")
    public Map<String, Object> confirmProposal(@PathVariable String id,
                                               @RequestBody ApiRequests.ConfirmRequest body) {
        Models.ProposalView proposal = proposals.confirmProposal(
                id, body.changes(), time.today(), null, "claude-code"
        );
        return ApiMaps.of("proposal", proposal);
    }

    @PostMapping("/proposals/{id}/discard")
    public Map<String, Object> discardProposal(@PathVariable String id) {
        return ApiMaps.of("proposal", proposals.discardProposal(id));
    }

    @PostMapping("/items/{id}/merge-preview")
    public Map<String, Object> mergePreview(@PathVariable String id, @RequestBody ApiRequests.MergeRequest body) {
        return ApiMaps.of("preview", ledger.getMergePreview(id, WebController.requireTarget(body.intoItemId())));
    }

    @PostMapping("/items/{id}/merge")
    public Models.TimelineView merge(@PathVariable String id, @RequestBody ApiRequests.AgentMergeRequest body) {
        String day = time.today();
        String occurredOn = body.occurredOn() == null || body.occurredOn().isBlank()
                ? day : validateDate(body.occurredOn(), day);
        Models.Item item = ledger.mergeItems(id, WebController.requireTarget(body.intoItemId()), occurredOn, null);
        return ledger.getTimeline(item.id());
    }

    @GetMapping("/reports/preview")
    public Models.ReportPreviewView reportPreview(
            @RequestParam(name = "preset", required = false) String preset,
            @RequestParam(name = "start", required = false) String start,
            @RequestParam(name = "end", required = false) String end) {
        String mode = preset == null || preset.isBlank() ? "this_week" : preset;
        Models.ResolvedPeriod period = resolvePeriod(mode, start, end);
        return reports.preview(period, mode, time.timeZone());
    }

    @PostMapping("/reports/finalize")
    public ResponseEntity<Map<String, Object>> finalizeReport(@RequestBody ApiRequests.FinalizeRequest body) {
        String mode = body.preset() == null || body.preset().isBlank() ? "this_week" : body.preset();
        Models.ResolvedPeriod period = resolvePeriod(mode, body.start(), body.end());
        if (body.expectedFingerprint() == null || body.expectedFingerprint().isBlank()) {
            throw new DomainException("缺少报告指纹，请先预览再定稿");
        }
        Models.ReportRecord report = reports.finalizeReport(period, time.timeZone(), body.expectedFingerprint());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiMaps.of("report", report));
    }

    @GetMapping("/report-skills")
    public Map<String, Object> listReportSkills() {
        return ApiMaps.of("skills", reportSkills.list());
    }

    @PostMapping("/report-skills/{kind}")
    public Map<String, Object> importReportSkill(@PathVariable String kind,
                                                 @RequestBody ApiRequests.ReportSkillRequest body) {
        Models.ReportSkillImport result = reportSkills.importSkill(kind, body == null ? null : body.content());
        return ApiMaps.of("skill", result.skill(), "created", result.created(), "renamed_from", result.renamedFrom());
    }

    @GetMapping("/reminders")
    public Map<String, Object> listReminders(@RequestParam(name = "all", required = false) String all) {
        boolean includeArchived = "1".equals(all) || "true".equalsIgnoreCase(all);
        return ApiMaps.of(
                "now", time.localOffsetIso(Instant.now()),
                "reminders", reminders.list(includeArchived)
        );
    }

    @GetMapping("/reminders/due")
    public Map<String, Object> dueReminders() {
        return ApiMaps.of("reminders", reminders.due());
    }

    @PostMapping("/reminders")
    public ResponseEntity<Map<String, Object>> createReminder(@RequestBody ApiRequests.ReminderRequest body) {
        Models.ReminderView reminder = reminders.create(WebController.toReminderInput(body), Instant.now(), "agent");
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiMaps.of("reminder", reminder));
    }

    @PostMapping("/reminders/{id}/ack")
    public Map<String, Object> ackReminder(@PathVariable String id) {
        return ApiMaps.of("reminder", reminders.ack(id, Instant.now()));
    }

    @PostMapping("/reminders/{id}/snooze")
    public Map<String, Object> snoozeReminder(@PathVariable String id,
                                              @RequestBody ApiRequests.SnoozeRequest body) {
        int minutes = body == null || body.minutes() == null ? 0 : body.minutes();
        return ApiMaps.of("reminder", reminders.snooze(id, minutes, Instant.now()));
    }

    @PostMapping("/reminders/{id}/done")
    public Map<String, Object> doneReminder(@PathVariable String id) {
        return ApiMaps.of("reminder", reminders.done(id, Instant.now()));
    }

    @PostMapping("/reminders/{id}/cancel")
    public Map<String, Object> cancelReminder(@PathVariable String id) {
        return ApiMaps.of("reminder", reminders.cancel(id, Instant.now()));
    }

    private Models.ResolvedPeriod resolvePeriod(String preset, String start, String end) {
        if (!WebController.PRESETS.contains(preset)) {
            throw new DomainException("日期范围类型无法识别");
        }
        return TimeService.resolvePeriod(preset, time.today(), start, end);
    }

    private static String validateDate(String date, String today) {
        if (!TimeService.isDateString(date)) {
            throw new DomainException("日期格式应为 YYYY-MM-DD");
        }
        if (date.compareTo(today) > 0) {
            throw new DomainException("工作日期不能晚于今天；计划请记作“计划中”事项");
        }
        return date;
    }
}
