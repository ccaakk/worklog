package com.worklog.domain;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class LedgerService {
    public static final Set<String> STATUSES = Set.of("planned", "in_progress", "blocked", "done", "dropped");
    public static final Set<String> PROGRESS_BASES = Set.of("stated", "confirmed_estimate");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TimeService time;

    public LedgerService(JdbcTemplate jdbc, ObjectMapper json, TimeService time) {
        this.jdbc = jdbc;
        this.json = json;
        this.time = time;
    }

    public static class CreateItemInput {
        public String title;
        public String category;
        public String detail;
        public String status;
        public Integer progress;
        public String progressBasis;
        public String occurredOn;
        public String summary = "";
        public String evidence;
        public String actor = "manual";
        public String noteId;
        public String proposalId;
        public Boolean activity;
    }

    public static class UpdateItemInput {
        public boolean hasTitle;
        public boolean hasCategory;
        public boolean hasDetail;
        public boolean hasStatus;
        public boolean hasProgress;
        public boolean hasProgressBasis;
        public String title;
        public String category;
        public String detail;
        public String status;
        public Integer progress;
        public String progressBasis;
        public String occurredOn;
        public String summary = "";
        public String evidence;
        public String actor = "manual";
        public String noteId;
        public String proposalId;
        public Boolean activity;

        public UpdateItemInput title(String value) {
            hasTitle = true;
            title = value;
            return this;
        }

        public UpdateItemInput category(String value) {
            hasCategory = true;
            category = value;
            return this;
        }

        public UpdateItemInput detail(String value) {
            hasDetail = true;
            detail = value;
            return this;
        }

        public UpdateItemInput status(String value) {
            hasStatus = true;
            status = value;
            return this;
        }

        public UpdateItemInput progress(Integer value) {
            hasProgress = true;
            progress = value;
            return this;
        }

        public UpdateItemInput progressBasis(String value) {
            hasProgressBasis = true;
            progressBasis = value;
            return this;
        }
    }

    public record UpdateResult(Models.Item item, Models.ItemEvent event, boolean changed) {
    }

    public record ItemNameRow(String itemId, String name, String normalizedName) {
    }

    public String resolveCanonicalId(String id) {
        String current = id;
        for (int i = 0; i < 20; i++) {
            List<String> found = jdbc.query(
                    "SELECT item_id FROM item_aliases WHERE alias_id = ?",
                    (rs, rowNum) -> rs.getString(1), current
            );
            if (found.isEmpty()) {
                return current;
            }
            current = found.get(0);
        }
        throw new DomainException("事项合并关系出现循环");
    }

    public List<String> groupIds(String canonicalId) {
        String canonical = resolveCanonicalId(canonicalId);
        List<String> ids = new ArrayList<>();
        ids.add(canonical);
        ids.addAll(jdbc.query(
                "SELECT alias_id FROM item_aliases WHERE item_id = ? ORDER BY alias_id",
                (rs, rowNum) -> rs.getString(1), canonical
        ));
        return ids;
    }

    public List<Models.ItemEvent> getGroupEvents(String itemId, String beforeDateExclusive) {
        List<String> ids = groupIds(itemId);
        String placeholders = String.join(",", ids.stream().map(x -> "?").toList());
        String dateClause = beforeDateExclusive != null ? "AND occurred_on < ?" : "";
        List<Object> args = new ArrayList<>(ids);
        if (beforeDateExclusive != null) {
            args.add(beforeDateExclusive);
        }
        return jdbc.query(
                "SELECT * FROM item_events WHERE item_id IN (" + placeholders + ") " + dateClause
                        + " ORDER BY occurred_on ASC, recorded_at ASC, id ASC",
                this::mapEvent, args.toArray()
        );
    }

    public List<Models.ItemEvent> getGroupEvents(String itemId) {
        return getGroupEvents(itemId, null);
    }

    public static Models.ReplayState replay(List<Models.ItemEvent> events, String canonicalId) {
        String status = "planned";
        Integer progress = null;
        String progressBasis = null;
        String title = null;
        String category = null;
        String detail = null;
        String lastDoneEntryDate = null;
        Long lastDoneEntryEventId = null;
        String anyTitle = null;

        for (Models.ItemEvent event : events) {
            Map<String, Object> patch = event.patch() == null ? Map.of() : event.patch();
            if (patch.get("title") instanceof String value) {
                anyTitle = value;
                if (event.itemId().equals(canonicalId)) {
                    title = value;
                }
            }
            if (patch.containsKey("category") && event.itemId().equals(canonicalId)) {
                category = patch.get("category") instanceof String value ? value : null;
            }
            if (patch.containsKey("detail") && event.itemId().equals(canonicalId)) {
                detail = patch.get("detail") instanceof String value ? value : null;
            }
            if (patch.containsKey("status") && patch.get("status") instanceof String next) {
                if (next.equals("done") && !status.equals("done")) {
                    lastDoneEntryDate = event.occurredOn();
                    lastDoneEntryEventId = event.id();
                } else if (!next.equals("done")) {
                    lastDoneEntryDate = null;
                    lastDoneEntryEventId = null;
                }
                status = next;
            }
            if (patch.containsKey("progress")) {
                Object next = patch.get("progress");
                if (next == null) {
                    progress = null;
                    progressBasis = null;
                } else if (next instanceof Number number) {
                    progress = number.intValue();
                    progressBasis = "confirmed_estimate".equals(patch.get("progress_basis"))
                            ? "confirmed_estimate" : "stated";
                }
            } else if (patch.containsKey("progress_basis") && progress != null) {
                progressBasis = "confirmed_estimate".equals(patch.get("progress_basis"))
                        ? "confirmed_estimate" : "stated";
            }
        }
        return new Models.ReplayState(status, progress, progressBasis, title != null ? title : anyTitle,
                category, detail, lastDoneEntryDate, lastDoneEntryEventId, events, canonicalId);
    }

    public Models.ReplayState stateAt(String itemId, String beforeDateExclusive) {
        String canonical = resolveCanonicalId(itemId);
        return replay(getGroupEvents(canonical, beforeDateExclusive), canonical);
    }

    public Models.ReplayState stateAt(String itemId) {
        return stateAt(itemId, null);
    }

    private Models.Item rebuildItem(String canonicalId) {
        String canonical = resolveCanonicalId(canonicalId);
        Models.Item current = findItemRow(canonical);
        if (current == null) {
            throw new NotFoundException("事项不存在");
        }
        Models.ReplayState replayed = stateAt(canonical);
        String updatedAt = replayed.events().isEmpty()
                ? current.createdAt()
                : replayed.events().get(replayed.events().size() - 1).recordedAt();
        jdbc.update(
                "UPDATE items SET title = ?, category = ?, detail = ?, status = ?, progress = ?, progress_basis = ?, updated_at = ? WHERE id = ?",
                replayed.title() != null ? replayed.title() : current.title(),
                replayed.category(), replayed.detail(), replayed.status(), replayed.progress(), replayed.progressBasis(),
                updatedAt, canonical
        );
        Models.Item updated = findItemRow(canonical);
        if (updated == null) {
            throw new NotFoundException("事项不存在");
        }
        return updated;
    }

    private static void assertProgress(Integer progress) {
        if (progress != null && (progress < 0 || progress > 100)) {
            throw new DomainException("进度必须是 0 到 100 的整数");
        }
    }

    private static void assertStatus(String status) {
        if (status == null || !STATUSES.contains(status)) {
            throw new DomainException("事项状态无法识别");
        }
    }

    private Models.ItemState findPreDoneState(String canonicalId) {
        Models.ReplayState replayed = stateAt(canonicalId);
        if (replayed.lastDoneEntryEventId() == null) {
            return null;
        }
        int doneIndex = -1;
        for (int i = 0; i < replayed.events().size(); i++) {
            if (replayed.events().get(i).id() == replayed.lastDoneEntryEventId()) {
                doneIndex = i;
                break;
            }
        }
        if (doneIndex < 0) {
            return null;
        }
        Models.ReplayState pre = replay(replayed.events().subList(0, doneIndex), canonicalId);
        return new Models.ItemState(pre.status(), pre.progress(), pre.progressBasis());
    }

    @Transactional
    public Models.Item createItem(CreateItemInput input, String recordedAt) {
        String title = input.title == null ? "" : input.title.trim();
        if (title.isEmpty()) {
            throw new DomainException("事项名称不能为空");
        }
        String status = input.status == null ? "in_progress" : input.status;
        assertStatus(status);
        Integer progress = input.progress;
        assertProgress(progress);
        String basis = progress == null ? null : (input.progressBasis != null ? input.progressBasis : "stated");
        if (basis != null && !PROGRESS_BASES.contains(basis)) {
            throw new DomainException("进度依据无法识别");
        }
        String category = input.category == null || input.category.trim().isEmpty() ? null : input.category.trim();
        String detail = input.detail == null || input.detail.trim().isEmpty() ? null : input.detail.trim();
        String id = UUID.randomUUID().toString();
        String at = recordedAt != null ? recordedAt : time.nowIso();

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("title", title);
        patch.put("category", category);
        patch.put("detail", detail);
        patch.put("status", status);
        patch.put("progress", progress);
        patch.put("progress_basis", basis);

        boolean activity = input.activity != null
                ? input.activity
                : (!status.equals("planned") || progress != null);
        jdbc.update(
                "INSERT INTO items (id, title, category, detail, status, progress, progress_basis, created_at, updated_at, merged_into) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)",
                id, title, category, detail, status, progress, basis, at, at
        );
        registerItemName(id, title, "create", at);
        jdbc.update(
                "INSERT INTO item_events (item_id, occurred_on, recorded_at, kind, activity, patch_json, before_json, summary, evidence, note_id, proposal_id, actor) VALUES (?, ?, ?, 'create', ?, ?, NULL, ?, ?, ?, ?, ?)",
                id, input.occurredOn, at, activity ? 1 : 0, toJson(patch),
                input.summary == null ? "" : input.summary.trim(),
                input.evidence, input.noteId, input.proposalId, input.actor == null ? "manual" : input.actor
        );
        return rebuildItem(id);
    }

    @Transactional
    public UpdateResult updateItem(String itemId, UpdateItemInput input, String recordedAt) {
        String canonical = resolveCanonicalId(itemId);
        Models.Item current = findItemRow(canonical);
        if (current == null) {
            throw new NotFoundException("事项不存在");
        }
        String at = recordedAt != null ? recordedAt : time.nowIso();

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("title", current.title());
        before.put("category", current.category());
        before.put("detail", current.detail());
        before.put("status", current.status());
        before.put("progress", current.progress());
        before.put("progress_basis", current.progressBasis());
        Map<String, Object> patch = new LinkedHashMap<>();

        if (input.hasTitle) {
            String title = input.title == null ? "" : input.title.trim();
            if (title.isEmpty()) {
                throw new DomainException("事项名称不能为空");
            }
            if (!title.equals(current.title())) {
                patch.put("title", title);
            }
        }
        if (input.hasCategory) {
            String category = input.category == null || input.category.trim().isEmpty() ? null : input.category.trim();
            if (!Objects.equals(category, current.category())) {
                patch.put("category", category);
            }
        }
        if (input.hasDetail) {
            String detail = input.detail == null || input.detail.trim().isEmpty() ? null : input.detail.trim();
            if (!Objects.equals(detail, current.detail())) {
                patch.put("detail", detail);
            }
        }
        if (input.hasProgress) {
            assertProgress(input.progress);
            if (!Objects.equals(input.progress, current.progress())) {
                patch.put("progress", input.progress);
                patch.put("progress_basis", input.progress == null ? null : (input.progressBasis != null ? input.progressBasis : "stated"));
            } else if (input.progress != null && input.progressBasis != null && !input.progressBasis.equals(current.progressBasis())) {
                patch.put("progress_basis", input.progressBasis);
            }
        } else if (input.hasProgressBasis && current.progress() != null
                && !Objects.equals(input.progressBasis, current.progressBasis())) {
            if (input.progressBasis == null) {
                throw new DomainException("进度依据无法识别");
            }
            patch.put("progress_basis", input.progressBasis);
        }

        if (input.hasStatus) {
            assertStatus(input.status);
            if (!input.status.equals(current.status())) {
                patch.put("status", input.status);
                if (current.status().equals("done") && !input.status.equals("done") && !input.hasProgress) {
                    Models.ItemState pre = findPreDoneState(canonical);
                    if (pre != null) {
                        patch.put("progress", pre.progress());
                        patch.put("progress_basis", pre.progressBasis());
                    }
                }
            }
        }

        String summary = input.summary == null ? "" : input.summary.trim();
        if (patch.isEmpty() && summary.isEmpty()) {
            return new UpdateResult(current, null, false);
        }
        boolean stateChanged = (patch.containsKey("status") && !Objects.equals(patch.get("status"), current.status()))
                || (patch.containsKey("progress") && !Objects.equals(patch.get("progress"), current.progress()));
        boolean activity = input.activity != null ? input.activity : (stateChanged || !summary.isEmpty());
        String occurredOn = input.occurredOn != null ? input.occurredOn : at.substring(0, 10);

        if (patch.get("title") instanceof String newTitle) {
            registerItemName(canonical, current.title(), "rename", at);
            registerItemName(canonical, newTitle, "rename", at);
        }
        String patchJson = toJson(patch);
        String beforeJson = toJson(before);
        String actor = input.actor == null ? "manual" : input.actor;
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO item_events (item_id, occurred_on, recorded_at, kind, activity, patch_json, before_json, summary, evidence, note_id, proposal_id, actor) VALUES (?, ?, ?, 'update', ?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS
            );
            ps.setString(1, canonical);
            ps.setString(2, occurredOn);
            ps.setString(3, at);
            ps.setInt(4, activity ? 1 : 0);
            ps.setString(5, patchJson);
            ps.setString(6, beforeJson);
            ps.setString(7, summary);
            ps.setString(8, input.evidence);
            ps.setString(9, input.noteId);
            ps.setString(10, input.proposalId);
            ps.setString(11, actor);
            return ps;
        }, keyHolder);
        Number generatedKey = keyHolder.getKey();
        long eventId = generatedKey == null ? 0L : generatedKey.longValue();
        Models.Item item = rebuildItem(canonical);
        return new UpdateResult(item, getEvent(eventId), true);
    }

    public Models.Item resolveItem(String id) {
        String canonical = resolveCanonicalId(id);
        Models.Item row = findItemRow(canonical);
        if (row == null) {
            throw new NotFoundException("事项不存在");
        }
        return row;
    }

    public List<Models.Item> listItems(boolean includeMerged) {
        String sql = "SELECT * FROM items " + (includeMerged ? "" : "WHERE merged_into IS NULL")
                + " ORDER BY CASE status WHEN 'blocked' THEN 0 WHEN 'in_progress' THEN 1 WHEN 'planned' THEN 2 WHEN 'done' THEN 3 ELSE 4 END, updated_at DESC";
        return jdbc.query(sql, this::mapItem);
    }

    /**
     * Read-only snapshot of every non-merged item replayed as of {@code asOf} (exclusive),
     * matching the report period-end semantics; {@code asOf == null} means current state.
     * Items whose first event is on/after {@code asOf} did not exist yet and are omitted.
     */
    public Models.ItemsAsOf listItemsAsOf(String asOf) {
        List<String> ids = jdbc.query(
                "SELECT id FROM items WHERE merged_into IS NULL", (rs, rowNum) -> rs.getString(1)
        );
        List<Models.ItemSnapshot> items = new ArrayList<>();
        for (String id : ids) {
            Models.ReplayState replayed = stateAt(id, asOf);
            if (replayed.events().isEmpty()) {
                continue;
            }
            items.add(new Models.ItemSnapshot(
                    id,
                    replayed.title() != null ? replayed.title() : "（未命名事项）",
                    replayed.category(), replayed.status(), replayed.progress(), replayed.progressBasis(),
                    replayed.events().get(0).occurredOn(),
                    "done".equals(replayed.status()) ? replayed.lastDoneEntryDate() : null
            ));
        }
        items.sort((a, b) -> {
            boolean aNoCategory = a.category() == null || a.category().isBlank();
            boolean bNoCategory = b.category() == null || b.category().isBlank();
            if (aNoCategory != bNoCategory) {
                return aNoCategory ? 1 : -1;
            }
            if (!aNoCategory) {
                int byCategory = ReportService.compareTitle(a.category(), b.category(), a.itemId(), b.itemId());
                if (byCategory != 0) {
                    return byCategory;
                }
            }
            return ReportService.compareTitle(a.title(), b.title(), a.itemId(), b.itemId());
        });
        return new Models.ItemsAsOf(asOf, time.today(), items);
    }

    public List<String> listCategories() {
        return jdbc.query(
                "SELECT DISTINCT category FROM items WHERE merged_into IS NULL AND category IS NOT NULL AND TRIM(category) <> '' ORDER BY category",
                (rs, rowNum) -> rs.getString(1)
        );
    }

    /**
     * Read-only list of open items (in progress or blocked) whose last substantive activity
     * (an event with activity=1) is at least {@code days} before today, most idle first.
     * Pure renames/merges do not count as activity. Items with no activity event fall back to
     * their earliest event date.
     */
    public Models.StaleResult listStaleItems(int days, int limit, String today) {
        long todayEpoch = TimeService.parseDate(today).toEpochDay();
        List<Models.StaleItem> candidates = jdbc.query(
                """
                SELECT i.*,
                  (SELECT COALESCE(MAX(CASE WHEN e.activity = 1 THEN e.occurred_on END), MIN(e.occurred_on))
                     FROM item_events e WHERE e.item_id = i.id) AS last_active_on,
                  (SELECT e2.summary FROM item_events e2 WHERE e2.item_id = i.id
                    ORDER BY e2.occurred_on DESC, e2.id DESC LIMIT 1) AS last_summary,
                  (SELECT e2.occurred_on FROM item_events e2 WHERE e2.item_id = i.id
                    ORDER BY e2.occurred_on DESC, e2.id DESC LIMIT 1) AS last_occurred_on
                FROM items i
                WHERE i.merged_into IS NULL AND i.status IN ('in_progress', 'blocked')
                """,
                (rs, rowNum) -> {
                    Models.Item item = mapItem(rs, rowNum);
                    String lastActiveOn = rs.getString("last_active_on");
                    return new Models.StaleItem(
                            item.id(), item.title(), item.category(), item.detail(), item.status(),
                            item.progress(), item.progressBasis(), item.createdAt(), item.updatedAt(),
                            item.mergedInto(), lastActiveOn, 0,
                            rs.getString("last_summary"), rs.getString("last_occurred_on")
                    );
                }
        );
        List<Models.StaleItem> result = new ArrayList<>();
        for (Models.StaleItem candidate : candidates) {
            if (candidate.lastActiveOn() == null) {
                continue;
            }
            int daysIdle = (int) (todayEpoch - TimeService.parseDate(candidate.lastActiveOn()).toEpochDay());
            if (daysIdle >= days) {
                result.add(new Models.StaleItem(
                        candidate.id(), candidate.title(), candidate.category(), candidate.detail(),
                        candidate.status(), candidate.progress(), candidate.progressBasis(),
                        candidate.createdAt(), candidate.updatedAt(), candidate.mergedInto(),
                        candidate.lastActiveOn(), daysIdle, candidate.lastSummary(), candidate.lastOccurredOn()
                ));
            }
        }
        result.sort(Comparator.comparing(Models.StaleItem::lastActiveOn)
                .thenComparing(Models.StaleItem::title, Comparator.nullsLast(Comparator.naturalOrder())));
        return new Models.StaleResult(days, today, null,
                result.size() > limit ? List.copyOf(result.subList(0, limit)) : result);
    }

    /**
     * Historical variant of {@link #listStaleItems}: replays every non-merged item as of
     * {@code asOf} (exclusive) and measures idle days against {@code asOf} instead of today.
     * Live-row timestamps are omitted because they would reflect a later state.
     */
    public Models.StaleResult listStaleItemsAsOf(int days, int limit, String asOf) {
        long asOfEpoch = TimeService.parseDate(asOf).toEpochDay();
        List<String> ids = jdbc.query(
                "SELECT id FROM items WHERE merged_into IS NULL", (rs, rowNum) -> rs.getString(1)
        );
        List<Models.StaleItem> result = new ArrayList<>();
        for (String id : ids) {
            Models.ReplayState replayed = stateAt(id, asOf);
            if (replayed.events().isEmpty()
                    || !(replayed.status().equals("in_progress") || replayed.status().equals("blocked"))) {
                continue;
            }
            String lastActiveOn = null;
            for (Models.ItemEvent event : replayed.events()) {
                if (event.activity()) {
                    lastActiveOn = event.occurredOn();
                }
            }
            if (lastActiveOn == null) {
                lastActiveOn = replayed.events().get(0).occurredOn();
            }
            int daysIdle = (int) (asOfEpoch - TimeService.parseDate(lastActiveOn).toEpochDay());
            if (daysIdle < days) {
                continue;
            }
            Models.ItemEvent lastEvent = replayed.events().stream()
                    .max(Comparator.comparing(Models.ItemEvent::occurredOn).thenComparingLong(Models.ItemEvent::id))
                    .orElseThrow();
            result.add(new Models.StaleItem(
                    id,
                    replayed.title() != null ? replayed.title() : "（未命名事项）",
                    replayed.category(), replayed.detail(), replayed.status(),
                    replayed.progress(), replayed.progressBasis(), null, null, null,
                    lastActiveOn, daysIdle, lastEvent.summary(), lastEvent.occurredOn()
            ));
        }
        result.sort(Comparator.comparing(Models.StaleItem::lastActiveOn)
                .thenComparing(Models.StaleItem::title, Comparator.nullsLast(Comparator.naturalOrder())));
        return new Models.StaleResult(days, time.today(), asOf,
                result.size() > limit ? List.copyOf(result.subList(0, limit)) : result);
    }

    public void registerItemName(String itemId, String name, String source, String at) {
        if (itemId == null || name == null) {
            return;
        }
        String trimmed = name.trim();
        String normalized = TitleNormalizer.normalize(trimmed);
        if (normalized.isEmpty()) {
            return;
        }
        jdbc.update(
                "INSERT OR IGNORE INTO item_names (item_id, name, normalized_name, source, created_at) VALUES (?, ?, ?, ?, ?)",
                itemId, trimmed, normalized, source, at
        );
    }

    /** Only legacy databases (items present, names table empty) need the full backfill scan at startup. */
    public boolean needsItemNameBackfill() {
        Integer names = jdbc.queryForObject("SELECT COUNT(*) FROM item_names", Integer.class);
        if (names != null && names > 0) {
            return false;
        }
        Integer items = jdbc.queryForObject("SELECT COUNT(*) FROM items", Integer.class);
        return items != null && items > 0;
    }

    public List<ItemNameRow> listItemNames() {
        return jdbc.query(
                "SELECT item_id, name, normalized_name FROM item_names ORDER BY id",
                (rs, rowNum) -> new ItemNameRow(rs.getString("item_id"), rs.getString("name"), rs.getString("normalized_name"))
        );
    }

    /** Idempotent: fills item_names from current titles and historical titles found in item_events. */
    @Transactional
    public void backfillItemNames() {
        String at = time.nowIso();
        List<String[]> titles = new ArrayList<>();
        jdbc.query("SELECT id, title FROM items", rs -> {
            titles.add(new String[]{rs.getString("id"), rs.getString("title"), "backfill", at});
        });
        jdbc.query("SELECT item_id, recorded_at, patch_json, before_json FROM item_events ORDER BY id", rs -> {
            String itemId = rs.getString("item_id");
            String recordedAt = rs.getString("recorded_at");
            String createdAt = recordedAt == null || recordedAt.isBlank() ? at : recordedAt;
            for (String column : new String[]{"patch_json", "before_json"}) {
                Object title = parseMap(rs.getString(column)).get("title");
                if (title instanceof String value) {
                    titles.add(new String[]{itemId, value, "backfill", createdAt});
                }
            }
        });
        for (String[] row : titles) {
            registerItemName(row[0], row[1], row[2], row[3]);
        }
    }

    public Models.TimelineView getTimeline(String itemId) {
        return getTimelinePage(itemId, null, null);
    }

    /** Newest-first page of the item's timeline; {@code beforeId} is the last event id of the previous page. */
    public Models.TimelineView getTimelinePage(String itemId, Integer limit, Long beforeId) {
        Models.Item item = resolveItem(itemId);
        int pageSize = limit == null ? 100 : Math.max(1, Math.min(limit, 200));
        List<String> ids = groupIds(item.id());
        String placeholders = String.join(",", ids.stream().map(x -> "?").toList());
        Long totalRow = jdbc.queryForObject(
                "SELECT COUNT(*) FROM item_events WHERE item_id IN (" + placeholders + ")",
                Long.class, ids.toArray()
        );
        long total = totalRow == null ? 0L : totalRow;

        List<Object> args = new ArrayList<>(ids);
        String cursorClause = "";
        if (beforeId != null) {
            List<Models.ItemEvent> cursorRows = jdbc.query("SELECT * FROM item_events WHERE id = ?", this::mapEvent, beforeId);
            if (!cursorRows.isEmpty() && ids.contains(cursorRows.get(0).itemId())) {
                Models.ItemEvent cursor = cursorRows.get(0);
                cursorClause = " AND (occurred_on < ? OR (occurred_on = ? AND (recorded_at < ? OR (recorded_at = ? AND id < ?))))";
                args.add(cursor.occurredOn());
                args.add(cursor.occurredOn());
                args.add(cursor.recordedAt());
                args.add(cursor.recordedAt());
                args.add(cursor.id());
            }
        }
        args.add(pageSize + 1);
        List<Models.ItemEvent> rows = jdbc.query(
                "SELECT * FROM item_events WHERE item_id IN (" + placeholders + ")" + cursorClause
                        + " ORDER BY occurred_on DESC, recorded_at DESC, id DESC LIMIT ?",
                this::mapEvent, args.toArray()
        );
        boolean hasMore = rows.size() > pageSize;
        if (hasMore) {
            rows = new ArrayList<>(rows.subList(0, pageSize));
        }
        List<Models.TimelineEvent> events = rows.stream()
                .map(event -> Models.TimelineEvent.from(event, !event.itemId().equals(item.id())))
                .toList();
        return new Models.TimelineView(item, events, total, hasMore);
    }

    public List<Models.TimelineEvent> getTimelineEvents(String itemId) {
        Models.Item item = resolveItem(itemId);
        return getGroupEvents(item.id()).stream()
                .map(event -> Models.TimelineEvent.from(event, !event.itemId().equals(item.id())))
                .sorted((a, b) -> {
                    if (!a.occurredOn().equals(b.occurredOn())) {
                        return a.occurredOn().compareTo(b.occurredOn()) > 0 ? -1 : 1;
                    }
                    if (!a.recordedAt().equals(b.recordedAt())) {
                        return a.recordedAt().compareTo(b.recordedAt()) > 0 ? -1 : 1;
                    }
                    return Long.compare(b.id(), a.id());
                })
                .toList();
    }

    public Models.MergePreview getMergePreview(String sourceId, String targetId) {
        Models.Item source = resolveItem(sourceId);
        Models.Item target = resolveItem(targetId);
        validateMerge(source, target);

        Set<String> combined = new LinkedHashSet<>();
        combined.addAll(groupIds(source.id()));
        combined.addAll(groupIds(target.id()));
        List<Models.ItemEvent> events = getEventsForIds(new ArrayList<>(combined));
        Models.ReplayState replayed = replay(events, target.id());
        Models.MergeResulting resulting = new Models.MergeResulting(
                replayed.title() != null ? replayed.title() : target.title(),
                replayed.category(), replayed.status(), replayed.progress(), replayed.progressBasis()
        );
        return new Models.MergePreview(source, target, resulting, getGroupEvents(source.id()).size());
    }

    private void validateMerge(Models.Item source, Models.Item target) {
        if (source.mergedInto() != null || target.mergedInto() != null) {
            throw new DomainException("已合并的事项不能再次合并");
        }
        if (source.id().equals(target.id())) {
            throw new DomainException("不能把事项合并到自己");
        }
    }

    private List<Models.ItemEvent> getEventsForIds(List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", ids.stream().map(x -> "?").toList());
        return jdbc.query(
                "SELECT * FROM item_events WHERE item_id IN (" + placeholders + ") ORDER BY occurred_on ASC, recorded_at ASC, id ASC",
                this::mapEvent, ids.toArray()
        );
    }

    @Transactional
    public Models.Item mergeItems(String sourceId, String targetId, String occurredOn, String recordedAt) {
        Models.Item source = resolveItem(sourceId);
        Models.Item target = resolveItem(targetId);
        validateMerge(source, target);
        Models.MergePreview preview = getMergePreview(source.id(), target.id());
        String at = recordedAt != null ? recordedAt : time.nowIso();

        registerItemName(source.id(), source.title(), "merge", at);
        registerItemName(target.id(), target.title(), "merge", at);
        jdbc.update("UPDATE item_aliases SET item_id = ? WHERE item_id = ?", target.id(), source.id());
        jdbc.update(
                "INSERT INTO item_aliases (alias_id, item_id) VALUES (?, ?) ON CONFLICT(alias_id) DO UPDATE SET item_id = excluded.item_id",
                source.id(), target.id()
        );
        jdbc.update("UPDATE items SET merged_into = ?, updated_at = ? WHERE id = ?", target.id(), at, source.id());
        String summary = "合并了重复事项「" + source.title() + "」（合并前结果为：" + preview.resulting().title()
                + "，状态 " + preview.resulting().status() + "）";
        jdbc.update(
                "INSERT INTO item_events (item_id, occurred_on, recorded_at, kind, activity, patch_json, before_json, summary, evidence, note_id, proposal_id, actor) VALUES (?, ?, ?, 'merge', 0, '{}', NULL, ?, NULL, NULL, NULL, 'manual')",
                target.id(), occurredOn, at, summary
        );
        return rebuildItem(target.id());
    }

    public Models.ItemState preDoneState(String itemId) {
        return findPreDoneState(resolveCanonicalId(itemId));
    }

    private Models.Item findItemRow(String id) {
        List<Models.Item> rows = jdbc.query("SELECT * FROM items WHERE id = ?", this::mapItem, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Models.ItemEvent getEvent(long id) {
        return jdbc.queryForObject("SELECT * FROM item_events WHERE id = ?", this::mapEvent, id);
    }

    private Models.Item mapItem(ResultSet rs, int rowNum) throws SQLException {
        int progress = rs.getInt("progress");
        Integer progressValue = rs.wasNull() ? null : progress;
        return new Models.Item(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("category"),
                rs.getString("detail"),
                rs.getString("status"),
                progressValue,
                rs.getString("progress_basis"),
                rs.getString("created_at"),
                rs.getString("updated_at"),
                rs.getString("merged_into")
        );
    }

    private Models.ItemEvent mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new Models.ItemEvent(
                rs.getLong("id"),
                rs.getString("item_id"),
                rs.getString("occurred_on"),
                rs.getString("recorded_at"),
                rs.getString("kind"),
                rs.getInt("activity") != 0,
                parseMap(rs.getString("patch_json")),
                rs.getString("before_json") == null ? null : parseMap(rs.getString("before_json")),
                rs.getString("summary"),
                rs.getString("evidence"),
                rs.getString("note_id"),
                rs.getString("proposal_id"),
                rs.getString("actor")
        );
    }

    private Map<String, Object> parseMap(String raw) {
        if (raw == null || raw.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("无法序列化事件数据", ex);
        }
    }
}
