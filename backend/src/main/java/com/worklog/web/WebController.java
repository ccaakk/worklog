package com.worklog.web;

import com.worklog.domain.BackupService;
import com.worklog.domain.DomainException;
import com.worklog.domain.LedgerService;
import com.worklog.domain.Models;
import com.worklog.domain.ProposalService;
import com.worklog.domain.ReminderService;
import com.worklog.domain.ReportService;
import com.worklog.domain.ReportSkillService;
import com.worklog.domain.TimeService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api")
public class WebController {
    static final Set<String> PRESETS = Set.of("this_week", "last_week", "this_month", "last_month", "custom");

    private final LedgerService ledger;
    private final ProposalService proposals;
    private final ReportService reports;
    private final BackupService backups;
    private final ReportSkillService reportSkills;
    private final ReminderService reminders;
    private final TimeService time;

    public WebController(LedgerService ledger, ProposalService proposals, ReportService reports,
                         BackupService backups, ReportSkillService reportSkills, ReminderService reminders,
                         TimeService time) {
        this.ledger = ledger;
        this.proposals = proposals;
        this.reports = reports;
        this.backups = backups;
        this.reportSkills = reportSkills;
        this.reminders = reminders;
        this.time = time;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return ApiMaps.of(
                "app", "worklog-agent",
                "timezone", time.timeZone(),
                "today", time.today(),
                "now", time.localOffsetIso(Instant.now()),
                "pending_notes", proposals.countPendingNotes(),
                "pending_proposals", proposals.countPendingProposals()
        );
    }

    @GetMapping("/notes")
    public Map<String, Object> listNotes(@RequestParam(name = "limit", required = false) String limit) {
        return ApiMaps.of("notes", proposals.listNotes(parseLimit(limit, 30)));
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

    @GetMapping("/notes/search")
    public Models.NoteSearchResult searchNotes(@RequestParam(name = "q", required = false) String query,
                                               @RequestParam(name = "limit", required = false) String limit) {
        return proposals.searchNotes(query, parseLimit(limit, 20));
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
                                         @RequestParam(name = "limit", required = false) String limit) {
        return ledger.listStaleItems(parseDays(days), Math.max(1, Math.min(parseLimit(limit, 20), 50)), time.today());
    }

    @PostMapping("/proposals/{id}/confirm")
    public Map<String, Object> confirmProposal(@PathVariable String id,
                                               @RequestBody ApiRequests.ConfirmRequest body) {
        Models.ProposalView proposal = proposals.confirmProposal(
                id, body.changes(), time.today(), null, "web"
        );
        return ApiMaps.of("proposal", proposal);
    }

    @PostMapping("/proposals/{id}/discard")
    public Map<String, Object> discardProposal(@PathVariable String id) {
        return ApiMaps.of("proposal", proposals.discardProposal(id));
    }

    @GetMapping("/items")
    public Map<String, Object> listItems(@RequestParam(name = "include_merged", required = false) String includeMerged) {
        boolean include = "1".equals(includeMerged) || "true".equalsIgnoreCase(includeMerged);
        return ApiMaps.of(
                "items", ledger.listItems(include),
                "categories", ledger.listCategories(),
                "today", time.today()
        );
    }

    @PostMapping("/items")
    public ResponseEntity<Map<String, Object>> createItem(@RequestBody ApiRequests.CreateItemRequest body) {
        String day = time.today();
        String title = requireTrimmed(body.title(), "事项名称不能为空", 120);
        String category = body.category() == null ? null : body.category().trim();
        if (category != null && category.isEmpty()) {
            category = null;
        }
        if (category != null && category.length() > 40) {
            throw new DomainException("分类不能超过 40 字");
        }
        String detail = body.detail() == null ? null : body.detail().trim();
        if (detail != null && detail.isEmpty()) {
            detail = null;
        }
        if (detail != null && detail.length() > 2000) {
            throw new DomainException("需求说明不能超过 2000 字");
        }
        String status = body.status() == null ? "in_progress" : body.status();
        if (!LedgerService.STATUSES.contains(status)) {
            throw new DomainException("事项状态无法识别");
        }
        Integer progress = body.progress();
        validateProgress(progress);
        String basis = progress == null ? null : (body.progressBasis() == null ? "stated" : body.progressBasis());
        if (basis != null && !LedgerService.PROGRESS_BASES.contains(basis)) {
            throw new DomainException("进度依据无法识别");
        }
        String occurredOn = body.occurredOn() == null || body.occurredOn().isBlank()
                ? day : parseDateInput(body.occurredOn(), day);
        String summary = body.summary() == null ? "" : body.summary();
        if (summary.length() > 500) {
            throw new DomainException("进展说明不能超过 500 字");
        }
        LedgerService.CreateItemInput input = new LedgerService.CreateItemInput();
        input.title = title;
        input.category = category;
        input.detail = detail;
        input.status = status;
        input.progress = progress;
        input.progressBasis = basis;
        input.occurredOn = occurredOn;
        input.summary = summary;
        input.actor = "manual";
        Models.Item item = ledger.createItem(input, null);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiMaps.of("item", item));
    }

    @GetMapping("/items/{id}")
    public Models.TimelineView getItem(@PathVariable String id,
                                       @RequestParam(name = "limit", required = false) String limit,
                                       @RequestParam(name = "before_id", required = false) String beforeId) {
        return ledger.getTimelinePage(id, parseOptionalInt(limit), parseOptionalLong(beforeId));
    }

    @PatchMapping("/items/{id}")
    public Models.TimelineView patchItem(@PathVariable String id, @RequestBody Map<String, Object> body) {
        String day = time.today();
        LedgerService.UpdateItemInput input = new LedgerService.UpdateItemInput();
        input.actor = "manual";
        input.occurredOn = day;
        input.summary = "";
        if (body.containsKey("occurred_on") && body.get("occurred_on") != null) {
            String occurred = stringValue(body.get("occurred_on"));
            if (!occurred.isBlank()) {
                input.occurredOn = parseDateInput(occurred.trim(), day);
            }
        }
        if (body.containsKey("title")) {
            String title = stringValue(body.get("title"));
            if (title == null || title.trim().isEmpty()) {
                throw new DomainException("事项名称不能为空");
            }
            if (title.trim().length() > 120) {
                throw new DomainException("事项名称不能超过 120 字");
            }
            input.title(title);
        }
        if (body.containsKey("category")) {
            String category = body.get("category") == null ? null : stringValue(body.get("category"));
            if (category != null && category.length() > 40) {
                throw new DomainException("分类不能超过 40 字");
            }
            input.category(category);
        }
        if (body.containsKey("detail")) {
            String detail = body.get("detail") == null ? null : stringValue(body.get("detail"));
            if (detail != null && detail.trim().length() > 2000) {
                throw new DomainException("需求说明不能超过 2000 字");
            }
            input.detail(detail);
        }
        if (body.containsKey("status")) {
            String status = body.get("status") == null ? null : stringValue(body.get("status"));
            if (status == null || !LedgerService.STATUSES.contains(status)) {
                throw new DomainException("事项状态无法识别");
            }
            input.status(status);
        }
        if (body.containsKey("progress")) {
            Integer progress = integerOrNull(body.get("progress"));
            validateProgress(progress);
            input.progress(progress);
            if (progress == null) {
                input.progressBasis(null);
            } else {
                String basis = body.containsKey("progress_basis") && body.get("progress_basis") != null
                        ? stringValue(body.get("progress_basis")) : "stated";
                if (!LedgerService.PROGRESS_BASES.contains(basis)) {
                    throw new DomainException("进度依据无法识别");
                }
                input.progressBasis(basis);
            }
        } else if (body.containsKey("progress_basis")) {
            String basis = body.get("progress_basis") == null ? null : stringValue(body.get("progress_basis"));
            if (basis != null && !LedgerService.PROGRESS_BASES.contains(basis)) {
                throw new DomainException("进度依据无法识别");
            }
            input.progressBasis(basis);
        }
        if (body.containsKey("summary") && body.get("summary") != null) {
            String summary = stringValue(body.get("summary"));
            if (summary.length() > 500) {
                throw new DomainException("进展说明不能超过 500 字");
            }
            input.summary = summary;
        }
        LedgerService.UpdateResult result = ledger.updateItem(id, input, null);
        return ledger.getTimeline(result.item().id());
    }

    @PostMapping("/items/{id}/reopen")
    public Models.TimelineView reopenItem(@PathVariable String id,
                                          @RequestBody(required = false) ApiRequests.ReopenRequest body) {
        String day = time.today();
        Models.Item current = ledger.resolveItem(id);
        if (!current.status().equals("done")) {
            throw new DomainException("只有已完成的事项可以重新打开");
        }
        String occurredOn = body != null && body.occurredOn() != null && !body.occurredOn().isBlank()
                ? parseDateInput(body.occurredOn(), day) : day;
        LedgerService.UpdateItemInput input = new LedgerService.UpdateItemInput();
        input.status("in_progress");
        input.occurredOn = occurredOn;
        input.summary = "";
        input.actor = "manual";
        LedgerService.UpdateResult result = ledger.updateItem(current.id(), input, null);
        return ledger.getTimeline(result.item().id());
    }

    @PostMapping("/items/{id}/merge-preview")
    public Map<String, Object> mergePreview(@PathVariable String id, @RequestBody ApiRequests.MergeRequest body) {
        return ApiMaps.of("preview", ledger.getMergePreview(id, requireTarget(body.intoItemId())));
    }

    @PostMapping("/items/{id}/merge")
    public Models.TimelineView merge(@PathVariable String id, @RequestBody ApiRequests.MergeRequest body) {
        Models.Item item = ledger.mergeItems(id, requireTarget(body.intoItemId()), time.today(), null);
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

    @GetMapping("/reports/{id}")
    public Map<String, Object> getReport(@PathVariable String id) {
        return ApiMaps.of("report", reports.getReport(id));
    }

    @GetMapping("/reports/{id}/markdown")
    public ResponseEntity<byte[]> reportMarkdown(@PathVariable String id) {
        Models.ReportRecord report = reports.getReport(id);
        String path = report.filePath();
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String base = slash >= 0 ? path.substring(slash + 1) : path;
        String filename = "worklog-" + base.replace("\"", "");
        byte[] markdown = report.markdown().getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(MediaType.parseMediaType("text/markdown;charset=UTF-8"))
                .body(markdown);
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

    @DeleteMapping("/report-skills/{kind}")
    public Map<String, Object> deleteReportSkill(@PathVariable String kind) {
        Models.ReportSkillDelete result = reportSkills.deleteSkill(kind);
        return ApiMaps.of("skill", result.skill(), "removed", result.removed());
    }

    @PostMapping("/report-skills/{kind}/reveal")
    public Models.SkillReveal revealReportSkill(@PathVariable String kind) {
        return reportSkills.revealReportSkill(kind);
    }

    @GetMapping("/skills")
    public Map<String, Object> listSkills() {
        return ApiMaps.of("dir", reportSkills.skillsDir(), "skills", reportSkills.listAllSkills());
    }

    @PostMapping("/skills/{dir}/reveal")
    public Models.SkillReveal revealSkill(@PathVariable String dir) {
        return reportSkills.revealSkill(dir);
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
        Models.ReminderView reminder = reminders.create(toReminderInput(body), Instant.now(), "web");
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

    static Models.ReminderInput toReminderInput(ApiRequests.ReminderRequest body) {
        return new Models.ReminderInput(
                body.text(), body.remindAt(), body.repeatKind(), body.repeatWeekday(), body.repeatDay()
        );
    }

    @GetMapping("/backup/database")
    public void backupDatabase(HttpServletResponse response) throws IOException {
        BackupService.Snapshot snapshot = backups.dumpDatabase();
        try {
            response.setContentType("application/vnd.sqlite3");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + snapshot.filename().replace("\"", "") + "\"");
            response.setContentLengthLong(snapshot.size());
            try (InputStream in = Files.newInputStream(snapshot.path())) {
                in.transferTo(response.getOutputStream());
            }
        } finally {
            BackupService.deleteQuietly(snapshot.path());
        }
    }

    @GetMapping("/backup/json")
    public void backupJson(HttpServletResponse response) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + backups.jsonFilename().replace("\"", "") + "\"");
        backups.writeJson(response.getOutputStream());
        response.getOutputStream().flush();
    }

    Models.ResolvedPeriod resolvePeriod(String preset, String start, String end) {
        if (!PRESETS.contains(preset)) {
            throw new DomainException("日期范围类型无法识别");
        }
        return TimeService.resolvePeriod(preset, time.today(), start, end);
    }

    static int parseLimit(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    static int parseDays(String raw) {
        Integer value = parseOptionalInt(raw);
        int days = value == null ? 14 : value;
        return Math.max(1, Math.min(days, 365));
    }

    static Integer parseOptionalInt(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Long parseOptionalLong(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        throw new DomainException("请求格式不正确");
    }

    static String requireTrimmed(String value, String emptyMessage, int max) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new DomainException(emptyMessage);
        }
        if (trimmed.length() > max) {
            throw new DomainException("内容过长");
        }
        return trimmed;
    }

    static String requireTarget(String value) {
        if (value == null || value.isBlank()) {
            throw new DomainException("请选择要合并到的目标事项");
        }
        return value;
    }

    static Integer integerOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short) {
            long number = ((Number) value).longValue();
            if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
                throw new DomainException("进度必须是 0 到 100 的整数");
            }
            return (int) number;
        }
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d)) {
                throw new DomainException("进度必须是 0 到 100 的整数");
            }
            return (int) d;
        }
        throw new DomainException("进度必须是 0 到 100 的整数");
    }

    static void validateProgress(Integer progress) {
        if (progress != null && (progress < 0 || progress > 100)) {
            throw new DomainException("进度必须是 0 到 100 的整数");
        }
    }

    String parseDateInput(String date, String today) {
        if (!TimeService.isDateString(date)) {
            throw new DomainException("日期格式应为 YYYY-MM-DD");
        }
        if (date.compareTo(today) > 0) {
            throw new DomainException("工作日期不能晚于今天；计划请记作“计划中”事项");
        }
        return date;
    }
}
