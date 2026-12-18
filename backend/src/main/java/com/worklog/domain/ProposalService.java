package com.worklog.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ProposalService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TimeService time;
    private final ProposalValidator validator;
    private final LedgerService ledger;

    public ProposalService(JdbcTemplate jdbc, ObjectMapper json, TimeService time,
                           ProposalValidator validator, LedgerService ledger) {
        this.jdbc = jdbc;
        this.json = json;
        this.time = time;
        this.validator = validator;
        this.ledger = ledger;
    }

    private record ProposalRow(
            String id, String noteId, int attempt, String status, String summary,
            String error, String model, String proposedBy, String confirmedVia,
            String createdAt, String decidedAt
    ) {
    }

    private record NoteRow(
            String id, String rawText, String capturedAt, String capturedOn, String clientRequestId,
            String ignoredAt
    ) {
    }

    private record ChangeRow(String id, String changeJson, String decision) {
    }

    @Transactional
    public Models.NoteView createNote(String rawText, String capturedOn, String clientRequestId, String capturedAt) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) {
            throw new DomainException("先写点什么再交给 agent");
        }
        if (text.length() > 8000) {
            throw new DomainException("一条记录最多 8000 字");
        }
        String requestId = clientRequestId == null || clientRequestId.isBlank() ? null : clientRequestId.trim();
        if (requestId != null && requestId.length() > 200) {
            throw new DomainException("请求编号过长");
        }
        if (requestId != null) {
            List<String> existing = jdbc.query(
                    "SELECT id FROM notes WHERE client_request_id = ?",
                    (rs, rowNum) -> rs.getString(1), requestId
            );
            if (!existing.isEmpty()) {
                return getNote(existing.get(0));
            }
        }
        String id = UUID.randomUUID().toString();
        String at = capturedAt != null ? capturedAt : time.nowIso();
        jdbc.update(
                "INSERT INTO notes (id, raw_text, captured_at, captured_on, client_request_id) VALUES (?, ?, ?, ?, ?)",
                id, text, at, capturedOn, requestId
        );
        return getNote(id);
    }

    public Models.NoteView getNote(String id) {
        NoteRow note = findNote(id);
        if (note == null) {
            throw new NotFoundException("记录不存在");
        }
        return noteView(note);
    }

    public List<Models.NoteView> listNotes(int requestedLimit) {
        int limit = Math.max(1, Math.min(requestedLimit, 100));
        List<NoteRow> notes = jdbc.query(
                "SELECT * FROM notes ORDER BY captured_at DESC LIMIT ?", this::mapNote, limit
        );
        List<Models.NoteView> result = new ArrayList<>();
        for (NoteRow note : notes) {
            result.add(noteView(note));
        }
        return result;
    }

    /**
     * Notes that still need the agent: no proposal, or the latest attempt was discarded/failed,
     * and the user has not ignored the note from the inbox.
     */
    public List<Models.NoteView> listInbox(int requestedLimit) {
        int limit = Math.max(1, Math.min(requestedLimit, 100));
        List<NoteRow> notes = jdbc.query(
                """
                SELECT n.* FROM notes n
                LEFT JOIN proposals p ON p.id = (
                  SELECT p2.id FROM proposals p2 WHERE p2.note_id = n.id ORDER BY p2.attempt DESC LIMIT 1
                )
                WHERE n.ignored_at IS NULL AND (p.id IS NULL OR p.status IN ('discarded', 'failed'))
                ORDER BY n.captured_at DESC LIMIT ?
                """,
                this::mapNote, limit
        );
        List<Models.NoteView> result = new ArrayList<>();
        for (NoteRow note : notes) {
            result.add(noteView(note));
        }
        return result;
    }

    /**
     * Notes whose latest proposal is still waiting for the user's confirmation.
     */
    public List<Models.NoteView> listPending(int requestedLimit) {
        int limit = Math.max(1, Math.min(requestedLimit, 100));
        List<NoteRow> notes = jdbc.query(
                """
                SELECT n.* FROM notes n
                JOIN proposals p ON p.id = (
                  SELECT p2.id FROM proposals p2 WHERE p2.note_id = n.id ORDER BY p2.attempt DESC LIMIT 1
                )
                WHERE p.status = 'pending'
                ORDER BY n.captured_at DESC LIMIT ?
                """,
                this::mapNote, limit
        );
        List<Models.NoteView> result = new ArrayList<>();
        for (NoteRow note : notes) {
            result.add(noteView(note));
        }
        return result;
    }

    public int countPendingNotes() {
        Integer count = jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM notes n
                LEFT JOIN proposals p ON p.id = (
                  SELECT p2.id FROM proposals p2 WHERE p2.note_id = n.id ORDER BY p2.attempt DESC LIMIT 1
                )
                WHERE n.ignored_at IS NULL AND (p.id IS NULL OR p.status IN ('discarded', 'failed'))
                """,
                Integer.class
        );
        return count == null ? 0 : count;
    }

    /**
     * Full-text search over raw notes. Queries of 3+ characters use the FTS5 trigram index;
     * shorter queries (which trigrams cannot match) fall back to a LIKE scan.
     */
    public Models.NoteSearchResult searchNotes(String query, int requestedLimit) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            throw new DomainException("先输入关键词");
        }
        if (q.length() > 200) {
            q = q.substring(0, 200);
        }
        int limit = Math.max(1, Math.min(requestedLimit, 50));
        List<NoteRow> notes;
        if (q.length() >= 3) {
            String match = "\"" + q.replace("\"", "\"\"") + "\"";
            notes = jdbc.query(
                    """
                    SELECT n.* FROM notes_fts JOIN notes n ON n.rowid = notes_fts.rowid
                    WHERE notes_fts MATCH ?
                    ORDER BY bm25(notes_fts) LIMIT ?
                    """,
                    this::mapNote, match, limit
            );
        } else {
            String escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            notes = jdbc.query(
                    "SELECT * FROM notes WHERE raw_text LIKE ? ESCAPE '\\' ORDER BY captured_at DESC LIMIT ?",
                    this::mapNote, "%" + escaped + "%", limit
            );
        }
        List<Models.NoteHit> hits = new ArrayList<>();
        for (NoteRow note : notes) {
            hits.add(new Models.NoteHit(note.id(), note.rawText(), snippetOf(note.rawText(), q),
                    note.capturedOn(), note.capturedAt()));
        }
        return new Models.NoteSearchResult(q, hits);
    }

    /**
     * Notes captured inside {@code [start, end)} in chronological order, optionally including
     * ignored notes. {@code afterId} is an exclusive cursor from a previous page's
     * {@code next_after_id}. Spans are capped at 62 days to bound the response size.
     */
    public Models.NoteRangeResult listNotesInRange(String start, String end, int requestedLimit,
                                                   String afterId, boolean includeIgnored) {
        if (!TimeService.isDateString(start) || !TimeService.isDateString(end)) {
            throw new DomainException("日期格式应为 YYYY-MM-DD");
        }
        if (start.compareTo(end) >= 0) {
            throw new DomainException("日期范围无效：开始日期必须早于结束日期");
        }
        long spanDays = java.time.temporal.ChronoUnit.DAYS.between(
                TimeService.parseDate(start), TimeService.parseDate(end));
        if (spanDays > 62) {
            throw new DomainException("日期范围不能超过 62 天");
        }
        int limit = Math.max(1, Math.min(requestedLimit, 200));

        StringBuilder sql = new StringBuilder(
                "SELECT * FROM notes WHERE captured_on >= ? AND captured_on < ?");
        List<Object> args = new ArrayList<>();
        args.add(start);
        args.add(end);
        if (!includeIgnored) {
            sql.append(" AND ignored_at IS NULL");
        }
        if (afterId != null && !afterId.isBlank()) {
            NoteRow cursor = findNote(afterId.trim());
            if (cursor == null) {
                throw new DomainException("分页游标无效");
            }
            sql.append(" AND (captured_on > ? OR (captured_on = ? AND (captured_at > ? OR (captured_at = ? AND id > ?))))");
            args.add(cursor.capturedOn());
            args.add(cursor.capturedOn());
            args.add(cursor.capturedAt());
            args.add(cursor.capturedAt());
            args.add(cursor.id());
        }
        sql.append(" ORDER BY captured_on ASC, captured_at ASC, id ASC LIMIT ?");
        args.add(limit + 1);
        List<NoteRow> rows = jdbc.query(sql.toString(), this::mapNote, args.toArray());

        boolean hasMore = rows.size() > limit;
        List<NoteRow> page = hasMore ? rows.subList(0, limit) : rows;
        List<Models.NoteView> views = new ArrayList<>();
        for (NoteRow row : page) {
            views.add(noteView(row));
        }
        String nextAfterId = hasMore ? page.get(page.size() - 1).id() : null;
        return new Models.NoteRangeResult(start, end, views, hasMore, nextAfterId);
    }

    private static String snippetOf(String text, String query) {
        int index = text.toLowerCase(java.util.Locale.ROOT).indexOf(query.toLowerCase(java.util.Locale.ROOT));
        if (index < 0) {
            return text.length() > 120 ? text.substring(0, 120) + "…" : text;
        }
        int start = Math.max(0, index - 60);
        int end = Math.min(text.length(), index + query.length() + 60);
        return (start > 0 ? "…" : "") + text.substring(start, end) + (end < text.length() ? "…" : "");
    }

    /**
     * Hides an unprocessed note from the inbox without deleting anything. Notes that still have a
     * pending or already-applied proposal are ledger history and cannot be ignored.
     */
    @Transactional
    public Models.NoteView ignoreNote(String noteId) {
        NoteRow note = findNote(noteId);
        if (note == null) {
            throw new NotFoundException("记录不存在");
        }
        ProposalRow latest = latestProposalRow(noteId);
        if (latest != null && (latest.status().equals("pending") || latest.status().equals("applied")
                || latest.status().equals("partially_applied"))) {
            throw new ConflictException("这条原话已有待确认或已入账的建议，不能忽略");
        }
        if (note.ignoredAt() == null) {
            jdbc.update("UPDATE notes SET ignored_at = ? WHERE id = ?", time.nowIso(), noteId);
        }
        return getNote(noteId);
    }

    @Transactional
    public Models.NoteView unignoreNote(String noteId) {
        NoteRow note = findNote(noteId);
        if (note == null) {
            throw new NotFoundException("记录不存在");
        }
        if (note.ignoredAt() != null) {
            jdbc.update("UPDATE notes SET ignored_at = NULL WHERE id = ?", noteId);
        }
        return getNote(noteId);
    }

    private Models.NoteView noteView(NoteRow note) {
        ProposalRow proposal = latestProposalRow(note.id());
        return new Models.NoteView(note.id(), note.rawText(), note.capturedAt(), note.capturedOn(),
                note.clientRequestId(), note.ignoredAt(), proposal == null ? null : proposalView(proposal));
    }

    public int countPendingProposals() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM proposals WHERE status = 'pending'", Integer.class);
        return count == null ? 0 : count;
    }

    public Models.ProposalView latestProposal(String noteId) {
        ProposalRow row = latestProposalRow(noteId);
        return row == null ? null : proposalView(row);
    }

    public Models.ProposalView getProposal(String proposalId) {
        ProposalRow row = findProposal(proposalId);
        if (row == null) {
            throw new NotFoundException("整理建议不存在");
        }
        return proposalView(row);
    }

    @Transactional
    public Models.ProposalView submitProposal(String noteId, Models.RawCapture raw, String today,
                                             String proposedBy, String recordedAt) {
        NoteRow note = findNote(noteId);
        if (note == null) {
            throw new NotFoundException("记录不存在");
        }
        ProposalRow latest = latestProposalRow(noteId);
        if (latest != null) {
            if (latest.status().equals("pending")) {
                return getProposal(latest.id());
            }
            if (latest.status().equals("applied") || latest.status().equals("partially_applied")) {
                throw new ConflictException("这条原话已经入账，不能重复提交建议；如需补充请新记一条原话");
            }
        }
        Models.ValidatedCapture validated = validator.validateCapture(raw, note.rawText(), today);
        String at = recordedAt != null ? recordedAt : time.nowIso();
        Integer maxAttempt = jdbc.queryForObject(
                "SELECT COALESCE(MAX(attempt), 0) FROM proposals WHERE note_id = ?", Integer.class, noteId
        );
        int attempt = (maxAttempt == null ? 0 : maxAttempt) + 1;
        String id = UUID.randomUUID().toString();
        boolean noChanges = validated.changes().isEmpty();
        String status = noChanges ? "applied" : "pending";
        String summary = validated.summary() == null || validated.summary().isBlank() ? null : validated.summary().trim();
        jdbc.update(
                "INSERT INTO proposals (id, note_id, attempt, status, summary, error, model, proposed_by, confirmed_via, created_at, decided_at) VALUES (?, ?, ?, ?, ?, NULL, NULL, ?, NULL, ?, ?)",
                id, noteId, attempt, status, summary,
                proposedBy == null || proposedBy.isBlank() ? "claude-code" : proposedBy,
                at, noChanges ? at : null
        );
        int position = 0;
        for (Models.ProposedChange change : validated.changes()) {
            String changeId = UUID.randomUUID().toString();
            Models.ProposedChange stored = change.withId(changeId);
            jdbc.update(
                    "INSERT INTO proposal_changes (id, proposal_id, `position`, change_json, decision) VALUES (?, ?, ?, ?, NULL)",
                    changeId, id, position++, toJson(stored)
            );
        }
        return getProposal(id);
    }

    @Transactional
    public Models.ProposalView discardProposal(String proposalId) {
        ProposalRow row = findProposal(proposalId);
        if (row == null) {
            throw new NotFoundException("整理建议不存在");
        }
        if (!row.status().equals("pending")) {
            throw new ConflictException("只有待确认的建议可以丢弃");
        }
        jdbc.update("UPDATE proposals SET status = 'discarded', decided_at = ? WHERE id = ?", time.nowIso(), proposalId);
        return getProposal(proposalId);
    }

    /**
     * Applies the user-approved selections as append-only events in one transaction.
     * Selections are raw maps because the difference between an omitted field and an
     * explicit null is meaningful for category/progress.
     */
    @Transactional
    public Models.ProposalView confirmProposal(String proposalId, List<Map<String, Object>> selections,
                                               String today, String recordedAt, String confirmedVia) {
        ProposalRow row = findProposal(proposalId);
        if (row == null) {
            throw new NotFoundException("整理建议不存在");
        }
        if (!row.status().equals("pending")) {
            throw new ConflictException("这条建议已经处理过，请刷新后再看");
        }
        Models.ProposalView view = proposalView(row);
        Map<String, Map<String, Object>> selectionById = new HashMap<>();
        if (selections != null) {
            for (Map<String, Object> selection : selections) {
                if (selection != null && selection.get("id") instanceof String id) {
                    selectionById.put(id, selection);
                }
            }
        }
        String at = recordedAt != null ? recordedAt : time.nowIso();
        int accepted = 0;
        int ignored = 0;

        for (Models.ProposedChange change : view.changes()) {
            Map<String, Object> selection = selectionById.get(change.id());
            if (selection == null || !Boolean.TRUE.equals(selection.get("accept"))) {
                ignored += 1;
                jdbc.update("UPDATE proposal_changes SET decision = 'ignored' WHERE id = ?", change.id());
                continue;
            }
            String occurredOn = has(selection, "occurred_on") && selection.get("occurred_on") != null
                    ? stringOrNull(selection.get("occurred_on"))
                    : change.occurredOn();
            validateDate(occurredOn, today);
            Set<String> proposedFields = new LinkedHashSet<>(change.fields() == null ? List.of() : change.fields());

            if (change.kind().equals("create")) {
                String title = (has(selection, "title") ? stringOrNull(selection.get("title")) : change.title());
                title = title == null ? "" : title.trim();
                if (title.isEmpty()) {
                    throw new DomainException("事项名称不能为空");
                }
                String status = has(selection, "status") ? stringOrNull(selection.get("status")) : change.status();
                if (status == null) {
                    status = "in_progress";
                }
                if (!LedgerService.STATUSES.contains(status)) {
                    throw new DomainException("事项状态无法识别");
                }
                Integer progress = has(selection, "progress")
                        ? integerOrNull(selection.get("progress"))
                        : change.progress();
                validateProgress(progress);
                String basis = null;
                if (progress != null) {
                    basis = has(selection, "progress_basis")
                            ? stringOrNull(selection.get("progress_basis"))
                            : change.progressBasis();
                    if (basis == null) {
                        basis = "confirmed_estimate";
                    }
                    if (!LedgerService.PROGRESS_BASES.contains(basis)) {
                        throw new DomainException("进度依据无法识别");
                    }
                }
                String category = has(selection, "category")
                        ? stringOrNull(selection.get("category"))
                        : change.category();
                String detail = has(selection, "detail")
                        ? stringOrNull(selection.get("detail"))
                        : change.detail();
                if (detail != null && detail.trim().length() > 2000) {
                    throw new DomainException("需求说明不能超过 2000 字");
                }

                LedgerService.CreateItemInput input = new LedgerService.CreateItemInput();
                input.title = title;
                input.category = category == null || category.trim().isEmpty() ? null : category.trim();
                input.detail = detail == null || detail.trim().isEmpty() ? null : detail.trim();
                input.status = status;
                input.progress = progress;
                input.progressBasis = basis;
                input.occurredOn = occurredOn;
                input.summary = change.summary();
                input.evidence = change.evidence();
                input.actor = "agent";
                input.noteId = row.noteId();
                input.proposalId = row.id();
                input.activity = !status.equals("planned") || progress != null;
                ledger.createItem(input, at);
            } else {
                String targetId = has(selection, "target_item_id") && selection.get("target_item_id") != null
                        ? stringOrNull(selection.get("target_item_id"))
                        : change.targetItemId();
                if (targetId == null || targetId.isBlank()) {
                    throw new DomainException("没有指定要更新哪个事项");
                }
                Models.Item target = ledger.resolveItem(targetId);
                LedgerService.UpdateItemInput patch = new LedgerService.UpdateItemInput();
                patch.occurredOn = occurredOn;
                patch.actor = "agent";
                patch.noteId = row.noteId();
                patch.proposalId = row.id();
                patch.summary = change.summary();
                patch.evidence = change.evidence();
                if (proposedFields.contains("title")) {
                    String title = has(selection, "title") ? stringOrNull(selection.get("title")) : change.title();
                    title = title == null ? "" : title.trim();
                    if (title.isEmpty()) {
                        throw new DomainException("事项名称不能为空");
                    }
                    patch.title(title);
                }
                if (proposedFields.contains("category")) {
                    patch.category(has(selection, "category")
                            ? stringOrNull(selection.get("category")) : change.category());
                }
                if (proposedFields.contains("detail")) {
                    String detail = has(selection, "detail")
                            ? stringOrNull(selection.get("detail")) : change.detail();
                    if (detail != null && detail.trim().length() > 2000) {
                        throw new DomainException("需求说明不能超过 2000 字");
                    }
                    patch.detail(detail == null || detail.trim().isEmpty() ? null : detail.trim());
                }
                if (proposedFields.contains("status")) {
                    String status = has(selection, "status")
                            ? stringOrNull(selection.get("status")) : change.status();
                    patch.status(status == null ? target.status() : status);
                }
                if (proposedFields.contains("progress")) {
                    Integer progress = has(selection, "progress")
                            ? integerOrNull(selection.get("progress")) : change.progress();
                    validateProgress(progress);
                    patch.progress(progress);
                    if (progress == null) {
                        patch.progressBasis(null);
                    } else {
                        String basis = has(selection, "progress_basis")
                                ? stringOrNull(selection.get("progress_basis")) : change.progressBasis();
                        if (basis == null) {
                            basis = "confirmed_estimate";
                        }
                        if (!LedgerService.PROGRESS_BASES.contains(basis)) {
                            throw new DomainException("进度依据无法识别");
                        }
                        patch.progressBasis(basis);
                    }
                }
                ledger.updateItem(target.id(), patch, at);
            }
            accepted += 1;
            jdbc.update("UPDATE proposal_changes SET decision = 'accepted' WHERE id = ?", change.id());
        }

        String status = accepted == 0 ? "discarded" : ignored == 0 ? "applied" : "partially_applied";
        jdbc.update(
                "UPDATE proposals SET status = ?, decided_at = ?, confirmed_via = ? WHERE id = ?",
                status, at, confirmedVia == null ? "web" : confirmedVia, proposalId
        );
        return getProposal(proposalId);
    }

    private static boolean has(Map<String, Object> map, String key) {
        return map.containsKey(key);
    }

    private static String stringOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        throw new DomainException("确认内容格式无效");
    }

    private static Integer integerOrNull(Object value) {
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

    private static void validateDate(String date, String today) {
        if (!TimeService.isDateString(date)) {
            throw new DomainException("日期格式应为 YYYY-MM-DD");
        }
        if (date.compareTo(today) > 0) {
            throw new DomainException("不能把工作记到未来日期；计划可以直接新建为“计划中”事项");
        }
    }

    private static void validateProgress(Integer progress) {
        if (progress != null && (progress < 0 || progress > 100)) {
            throw new DomainException("进度必须是 0 到 100 的整数");
        }
    }

    private Models.ProposalView proposalView(ProposalRow row) {
        List<ChangeRow> changes = jdbc.query(
                "SELECT id, change_json, decision FROM proposal_changes WHERE proposal_id = ? ORDER BY `position` ASC",
                (rs, rowNum) -> new ChangeRow(rs.getString("id"), rs.getString("change_json"), rs.getString("decision")),
                row.id()
        );
        List<Models.ProposedChange> views = new ArrayList<>();
        for (ChangeRow change : changes) {
            Models.ProposedChange parsed;
            try {
                parsed = json.readValue(change.changeJson(), Models.ProposedChange.class);
            } catch (Exception ex) {
                throw new IllegalStateException("建议内容损坏: " + change.id(), ex);
            }
            views.add(new Models.ProposedChange(
                    change.id(), parsed.kind(), parsed.targetItemId(), parsed.occurredOn(), parsed.title(),
                    parsed.category(), parsed.status(), parsed.progress(), parsed.progressBasis(),
                    parsed.summary(), parsed.evidence(), parsed.fields() == null ? List.of() : parsed.fields(),
                    change.decision(), parsed.detail()
            ));
        }
        return new Models.ProposalView(row.id(), row.noteId(), row.attempt(), row.status(), row.summary(),
                row.error(), row.model(), row.proposedBy(), row.confirmedVia(), row.createdAt(), row.decidedAt(), views);
    }

    private ProposalRow findProposal(String id) {
        List<ProposalRow> rows = jdbc.query("SELECT * FROM proposals WHERE id = ?", this::mapProposal, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private ProposalRow latestProposalRow(String noteId) {
        List<ProposalRow> rows = jdbc.query(
                "SELECT * FROM proposals WHERE note_id = ? ORDER BY attempt DESC LIMIT 1",
                this::mapProposal, noteId
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    private NoteRow findNote(String id) {
        List<NoteRow> rows = jdbc.query("SELECT * FROM notes WHERE id = ?", this::mapNote, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private NoteRow mapNote(ResultSet rs, int rowNum) throws SQLException {
        return new NoteRow(rs.getString("id"), rs.getString("raw_text"), rs.getString("captured_at"),
                rs.getString("captured_on"), rs.getString("client_request_id"), rs.getString("ignored_at"));
    }

    private ProposalRow mapProposal(ResultSet rs, int rowNum) throws SQLException {
        return new ProposalRow(rs.getString("id"), rs.getString("note_id"), rs.getInt("attempt"),
                rs.getString("status"), rs.getString("summary"), rs.getString("error"), rs.getString("model"),
                rs.getString("proposed_by"), rs.getString("confirmed_via"), rs.getString("created_at"),
                rs.getString("decided_at"));
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("无法序列化建议内容", ex);
        }
    }
}
