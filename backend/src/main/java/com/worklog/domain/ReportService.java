package com.worklog.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ibm.icu.text.Collator;
import com.ibm.icu.util.ULocale;
import com.worklog.config.WorklogProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class ReportService {
    public static final List<String> RULE_NOTES = List.of(
            "按事情发生的日期归入周期，周期包含开始日、不包含结束日；后来补记到该日期的工作仍进入对应周期。",
            "完成、推进中等状态以周期结束时的状态为准；状态由已确认的追加记录还原。",
            "完成率 = 本期完成事项数 ÷（本期完成事项数 + 期末仍在推进或受阻且本期有记录的事项数）。",
            "进度达到 100% 不等于完成；只有状态为已完成且完成发生在期内，才计入本期完成。",
            "未确认的估算不会进入正式记录；确认过的估算仍标为估算。纯标题、分类更正和合并不算本期有进展。"
    );

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TimeService time;
    private final LedgerService ledger;
    private final Path reportDir;

    public ReportService(JdbcTemplate jdbc, ObjectMapper json, TimeService time,
                         LedgerService ledger, WorklogProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.time = time;
        this.ledger = ledger;
        this.reportDir = properties.reportDirPath();
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static Double average(List<Integer> values) {
        if (values.isEmpty()) {
            return null;
        }
        int sum = 0;
        for (Integer value : values) {
            sum += value;
        }
        return round1(sum / (double) values.size());
    }

    private static List<String> patchLabels(Map<String, Object> patch) {
        List<String> labels = new ArrayList<>();
        if (patch.get("status") instanceof String status) {
            String name = switch (status) {
                case "planned" -> "计划中";
                case "in_progress" -> "推进中";
                case "blocked" -> "受阻";
                case "done" -> "完成";
                case "dropped" -> "放弃";
                default -> status;
            };
            labels.add("状态 → " + name);
        }
        if (patch.containsKey("progress")) {
            Object progress = patch.get("progress");
            if (progress == null) {
                labels.add("进度 → 未评估");
            } else {
                String basis = "confirmed_estimate".equals(patch.get("progress_basis")) ? "估算"
                        : "stated".equals(patch.get("progress_basis")) ? "明确" : "";
                String value = progress instanceof Number number ? JsJson.jsNumber(number) : String.valueOf(progress);
                labels.add("进度 → " + value + "%" + (basis.isEmpty() ? "" : "（" + basis + "）"));
            }
        } else if (patch.containsKey("progress_basis")) {
            labels.add("confirmed_estimate".equals(patch.get("progress_basis")) ? "进度改记为估算" : "进度改记为明确值");
        }
        if (patch.get("title") instanceof String title) {
            labels.add("名称 → " + title);
        }
        if (patch.containsKey("category")) {
            labels.add("分类 → " + (patch.get("category") instanceof String category ? category : "无"));
        }
        if (patch.containsKey("detail")) {
            labels.add(patch.get("detail") == null ? "需求说明已清空" : "需求说明已更新");
        }
        return labels;
    }

    private Models.ReportItem reportItem(Models.ReportItem base, List<Models.ItemEvent> events) {
        List<Models.ReportEvent> reportEvents = new ArrayList<>();
        for (Models.ItemEvent event : events) {
            if (event.kind().equals("merge")) {
                continue;
            }
            List<String> changes = patchLabels(event.patch() == null ? Map.of() : event.patch());
            String summary = event.summary() == null ? "" : event.summary();
            if (!summary.isEmpty() || !changes.isEmpty()) {
                reportEvents.add(new Models.ReportEvent(event.id(), event.occurredOn(), summary, event.evidence(), changes));
            }
        }
        return new Models.ReportItem(base.itemId(), base.title(), base.category(), base.detail(), base.status(),
                base.progress(), base.progressBasis(), base.firstSeenOn(), base.doneOn(), base.lastActiveOn(),
                reportEvents);
    }

    private static Models.ReportMetrics computeMetrics(List<Models.ReportItem> completed, List<Models.ReportItem> active) {
        List<Models.ReportItem> knownItems = active.stream().filter(item -> item.progress() != null).toList();
        List<Models.ReportItem> statedItems = knownItems.stream()
                .filter(item -> "stated".equals(item.progressBasis())).toList();
        List<Models.ReportItem> estimatedItems = knownItems.stream()
                .filter(item -> "confirmed_estimate".equals(item.progressBasis())).toList();
        int denominator = completed.size() + active.size();
        return new Models.ReportMetrics(
                completed.size(),
                active.size(),
                denominator,
                denominator == 0 ? null : completed.size() / (double) denominator,
                knownItems.size(),
                statedItems.size(),
                estimatedItems.size(),
                average(statedItems.stream().map(Models.ReportItem::progress).toList()),
                average(knownItems.stream().map(Models.ReportItem::progress).toList())
        );
    }

    private static String normalizedCategory(String category) {
        return category == null || category.isBlank() ? null : category;
    }

    private static List<Models.ReportCategoryMetrics> computeCategoryMetrics(
            List<Models.ReportItem> completed, List<Models.ReportItem> active) {
        List<String> categories = new ArrayList<>();
        for (Models.ReportItem item : completed) {
            String category = normalizedCategory(item.category());
            if (!categories.contains(category)) {
                categories.add(category);
            }
        }
        for (Models.ReportItem item : active) {
            String category = normalizedCategory(item.category());
            if (!categories.contains(category)) {
                categories.add(category);
            }
        }
        List<Models.ReportCategoryMetrics> rows = new ArrayList<>();
        for (String category : categories) {
            List<Models.ReportItem> categoryCompleted = completed.stream()
                    .filter(item -> Objects.equals(normalizedCategory(item.category()), category)).toList();
            List<Models.ReportItem> categoryActive = active.stream()
                    .filter(item -> Objects.equals(normalizedCategory(item.category()), category)).toList();
            String label = category == null ? "未分类" : category;
            rows.add(new Models.ReportCategoryMetrics(category, label,
                    computeMetrics(categoryCompleted, categoryActive)));
        }
        rows.sort((a, b) -> {
            boolean aUncategorized = a.category() == null;
            boolean bUncategorized = b.category() == null;
            if (aUncategorized != bUncategorized) {
                return aUncategorized ? 1 : -1;
            }
            return compareTitle(a.categoryLabel(), b.categoryLabel(), a.categoryLabel(), b.categoryLabel());
        });
        return rows;
    }

    public Models.ReportPayload computeReport(Models.ResolvedPeriod period, String timeZone) {
        String start = period.start();
        String end = period.end();
        List<String> itemIds = jdbc.query(
                "SELECT id FROM items WHERE merged_into IS NULL", (rs, rowNum) -> rs.getString(1)
        );
        List<Models.ReportItem> completed = new ArrayList<>();
        List<Models.ReportItem> active = new ArrayList<>();
        List<Models.ReportExcludedItem> excluded = new ArrayList<>();

        for (String itemId : itemIds) {
            Models.ReplayState replayed = ledger.stateAt(itemId, end);
            if (replayed.events().isEmpty()) {
                continue;
            }
            List<Models.ItemEvent> periodEvents = replayed.events().stream()
                    .filter(event -> event.occurredOn().compareTo(start) >= 0 && event.occurredOn().compareTo(end) < 0)
                    .toList();
            if (periodEvents.isEmpty() && (replayed.status().equals("done") || replayed.status().equals("dropped"))) {
                continue;
            }
            boolean hasActivity = periodEvents.stream().anyMatch(Models.ItemEvent::activity);
            boolean touched = !periodEvents.isEmpty();
            boolean doneInPeriod = replayed.status().equals("done")
                    && replayed.lastDoneEntryDate() != null
                    && replayed.lastDoneEntryDate().compareTo(start) >= 0
                    && replayed.lastDoneEntryDate().compareTo(end) < 0;
            Models.ReportItem base = new Models.ReportItem(
                    itemId,
                    replayed.title() != null ? replayed.title() : "（未命名事项）",
                    replayed.category(), replayed.detail(), replayed.status(),
                    replayed.progress(), replayed.progressBasis(),
                    replayed.events().get(0).occurredOn(),
                    "done".equals(replayed.status()) ? replayed.lastDoneEntryDate() : null,
                    lastActiveOn(replayed.events()),
                    List.of()
            );
            if (doneInPeriod) {
                completed.add(reportItem(base, periodEvents));
                continue;
            }
            if ((replayed.status().equals("in_progress") || replayed.status().equals("blocked")) && hasActivity) {
                active.add(reportItem(base, periodEvents));
                continue;
            }
            if (replayed.status().equals("planned") && touched) {
                excluded.add(new Models.ReportExcludedItem(itemId, base.title(), replayed.status(), "planned"));
                continue;
            }
            boolean droppedHere = periodEvents.stream()
                    .anyMatch(event -> "dropped".equals(event.patch().get("status")));
            if (replayed.status().equals("dropped") && droppedHere) {
                excluded.add(new Models.ReportExcludedItem(itemId, base.title(), replayed.status(), "dropped"));
                continue;
            }
            if ((replayed.status().equals("in_progress") || replayed.status().equals("blocked")) && !hasActivity) {
                excluded.add(new Models.ReportExcludedItem(itemId, base.title(), replayed.status(), "no_activity"));
            }
        }

        Comparator<Models.ReportItem> itemOrder = (a, b) -> compareTitle(a.title(), b.title(), a.itemId(), b.itemId());
        Comparator<Models.ReportExcludedItem> excludedOrder =
                (a, b) -> compareTitle(a.title(), b.title(), a.itemId(), b.itemId());
        completed.sort(itemOrder);
        active.sort(itemOrder);
        excluded.sort(excludedOrder);

        Models.ReportMetrics metrics = computeMetrics(completed, active);
        List<Models.ReportCategoryMetrics> categories = computeCategoryMetrics(completed, active);
        String fingerprint = fingerprint(period.kind(), start, end, timeZone, metrics, completed, active, excluded);
        return new Models.ReportPayload(
                period.kind(), start, end, period.label(), timeZone, time.nowIso(), metrics,
                completed, active, excluded, categories, RULE_NOTES, fingerprint
        );
    }

    private static String lastActiveOn(List<Models.ItemEvent> events) {
        String result = null;
        for (Models.ItemEvent event : events) {
            if (event.activity()) {
                result = event.occurredOn();
            }
        }
        return result;
    }

    static int compareTitle(String titleA, String titleB, String idA, String idB) {
        Collator collator = Collator.getInstance(ULocale.forLanguageTag("zh-CN"));
        int compared = collator.compare(titleA, titleB);
        return compared != 0 ? compared : idA.compareTo(idB);
    }

    private static String fingerprint(String kind, String periodStart, String periodEnd, String timeZone,
                                      Models.ReportMetrics metrics, List<Models.ReportItem> completed,
                                      List<Models.ReportItem> active, List<Models.ReportExcludedItem> excluded) {
        Map<String, Object> hashInput = new LinkedHashMap<>();
        hashInput.put("kind", kind);
        hashInput.put("period_start", periodStart);
        hashInput.put("period_end", periodEnd);
        hashInput.put("timezone", timeZone);

        Map<String, Object> metricsMap = new LinkedHashMap<>();
        metricsMap.put("completed", metrics.completed());
        metricsMap.put("active", metrics.active());
        metricsMap.put("denominator", metrics.denominator());
        metricsMap.put("completion_rate", metrics.completionRate());
        metricsMap.put("known_progress", metrics.knownProgress());
        metricsMap.put("stated_progress", metrics.statedProgress());
        metricsMap.put("estimated_progress", metrics.estimatedProgress());
        metricsMap.put("avg_stated", metrics.avgStated());
        metricsMap.put("avg_with_estimates", metrics.avgWithEstimates());
        hashInput.put("metrics", metricsMap);
        hashInput.put("completed", reportItemsForHash(completed));
        hashInput.put("active", reportItemsForHash(active));

        List<Map<String, Object>> excludedMaps = new ArrayList<>();
        for (Models.ReportExcludedItem item : excluded) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("item_id", item.itemId());
            map.put("title", item.title());
            map.put("status", item.status());
            map.put("reason", item.reason());
            excludedMaps.add(map);
        }
        hashInput.put("excluded", excludedMaps);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(JsJson.stringify(hashInput).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("无法计算报告指纹", ex);
        }
    }

    private static List<Map<String, Object>> reportItemsForHash(List<Models.ReportItem> items) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Models.ReportItem item : items) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("item_id", item.itemId());
            map.put("title", item.title());
            map.put("category", item.category());
            map.put("status", item.status());
            map.put("progress", item.progress());
            map.put("progress_basis", item.progressBasis());
            List<Map<String, Object>> events = new ArrayList<>();
            for (Models.ReportEvent event : item.events()) {
                Map<String, Object> eventMap = new LinkedHashMap<>();
                eventMap.put("id", event.id());
                eventMap.put("occurred_on", event.occurredOn());
                eventMap.put("summary", event.summary());
                eventMap.put("evidence", event.evidence());
                eventMap.put("changes", event.changes());
                events.add(eventMap);
            }
            map.put("events", events);
            result.add(map);
        }
        return result;
    }

    private static String statusName(String status) {
        return switch (status) {
            case "planned" -> "计划中";
            case "in_progress" -> "推进中";
            case "blocked" -> "受阻";
            case "done" -> "已完成";
            case "dropped" -> "已放弃";
            default -> status;
        };
    }

    private static String basisName(String basis) {
        if ("confirmed_estimate".equals(basis)) {
            return "估算（已确认）";
        }
        if ("stated".equals(basis)) {
            return "明确值";
        }
        return "未评估";
    }

    private static String pct(int numerator, int denominator) {
        double value = Math.round((numerator / (double) denominator) * 1000.0) / 10.0;
        return JsJson.jsNumber(value) + "%";
    }

    private static String valueOrDash(Double value) {
        return value == null ? "—" : JsJson.jsNumber(value) + "%";
    }

    public String renderReportMarkdown(Models.ReportPayload payload, int version) {
        Models.ReportMetrics m = payload.metrics();
        String title = switch (payload.kind()) {
            case "weekly" -> "周报";
            case "monthly" -> "月报";
            default -> "阶段报告";
        };
        List<String> lines = new ArrayList<>();
        lines.add("# " + title + " · " + payload.periodLabel());
        lines.add("");
        lines.add("> 统计区间：" + TimeService.fullDate(payload.periodStart()) + "至"
                + TimeService.fullDate(TimeService.addDays(payload.periodEnd(), -1))
                + "　时区：" + payload.timezone() + "　版本：v" + version);
        lines.add("");
        lines.add("## 一览");
        lines.add("");
        lines.add("- **完成率：" + (m.completionRate() == null ? "不适用" : pct(m.completed(), m.denominator()))
                + "**（" + m.completed() + " ÷ " + m.denominator()
                + "；分母为本期完成与期末仍在推进/受阻且本期有记录的事项）");
        lines.add("- 本期完成 **" + m.completed() + "** 项，推进中/受阻 **" + m.active() + "** 项");
        lines.add("- 明确进度平均值：**" + valueOrDash(m.avgStated()) + "**（"
                + m.statedProgress() + "/" + m.active() + " 项有明确值）");
        lines.add("- 计入已确认估算后的平均值：**" + valueOrDash(m.avgWithEstimates()) + "**（"
                + m.knownProgress() + "/" + m.active() + " 项有进度值，其中 " + m.estimatedProgress() + " 项为估算）");
        lines.add("");

        lines.add("## 本期完成（" + payload.completed().size() + "）");
        lines.add("");
        for (Models.ReportItem item : payload.completed()) {
            lines.add("- **" + item.title() + "**" + (item.category() != null ? " · " + item.category() : "")
                    + "　" + basisName(item.progressBasis())
                    + (item.progress() == null ? "" : " " + item.progress() + "%"));
            for (Models.ReportEvent event : item.events()) {
                String text = !event.summary().isEmpty() ? event.summary() : String.join("；", event.changes());
                lines.add("  - " + TimeService.shortDate(event.occurredOn()) + "　" + text);
            }
        }
        if (payload.completed().isEmpty()) {
            lines.add("- 本期没有完成事项。");
        }
        lines.add("");

        lines.add("## 本期推进中 / 受阻（" + payload.active().size() + "）");
        lines.add("");
        for (Models.ReportItem item : payload.active()) {
            String heading = ("- **" + item.title() + "**" + (item.category() != null ? " · " + item.category() : "")
                    + "　" + statusName(item.status()) + "　" + basisName(item.progressBasis())
                    + (item.progress() == null ? "" : " " + item.progress() + "%"));
            lines.add(stripTrailing(heading));
            for (Models.ReportEvent event : item.events()) {
                String text = !event.summary().isEmpty() ? event.summary() : String.join("；", event.changes());
                String suffix = event.changes().isEmpty() ? "" : "（" + String.join("；", event.changes()) + "）";
                lines.add("  - " + TimeService.shortDate(event.occurredOn()) + "　" + text + suffix);
            }
        }
        if (payload.active().isEmpty()) {
            lines.add("- 本期没有仍在推进或受阻且有记录的事项。");
        }
        lines.add("");

        lines.add("## 不计入完成率（" + payload.excluded().size() + "）");
        lines.add("");
        String[][] groups = {
                {"planned", "计划中、尚无进展", "还没有开工记录"},
                {"dropped", "本期放弃", "已放弃的事项"},
                {"no_activity", "持续在办、本期无记录", "期末仍在推进或受阻，但本期没有确认过进展、状态或工作记录"}
        };
        for (String[] group : groups) {
            List<Models.ReportExcludedItem> items = payload.excluded().stream()
                    .filter(item -> item.reason().equals(group[0])).toList();
            if (items.isEmpty()) {
                continue;
            }
            lines.add("### " + group[1]);
            lines.add("");
            for (Models.ReportExcludedItem item : items) {
                lines.add("- " + item.title() + " — " + group[2]);
            }
            lines.add("");
        }
        if (payload.excluded().isEmpty()) {
            lines.add("- 无。");
            lines.add("");
        }

        lines.add("## 统计口径");
        lines.add("");
        for (String note : payload.ruleNotes()) {
            lines.add("- " + note);
        }
        lines.add("");
        lines.add("报告由程序根据已确认记录生成，定稿后内容冻结。事实指纹：" + payload.fingerprint().substring(0, 12));
        lines.add("");
        return String.join("\n", lines);
    }

    private static String stripTrailing(String value) {
        int end = value.length();
        while (end > 0 && Character.isWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    /** Metadata of a finalized report version; preview never needs the stored payload or markdown. */
    private record ReportMeta(String id, int version, String finalizedAt, String fingerprint, String filePath) {
    }

    public Models.ReportPreviewView preview(Models.ResolvedPeriod period, String preset, String timeZone) {
        Models.ReportPayload preview = computeReport(period, timeZone);
        ReportMeta latest = latestReportMeta(period.kind(), period.start(), period.end());
        List<Models.ReportVersionView> versions = listReportMetasForPeriod(period.kind(), period.start(), period.end())
                .stream()
                .map(meta -> new Models.ReportVersionView(
                        meta.id(), meta.version(), meta.finalizedAt(), meta.fingerprint(),
                        meta.filePath(), latest != null && meta.id().equals(latest.id()),
                        meta.fingerprint().equals(preview.fingerprint())
                ))
                .toList();
        Models.ResolvedPeriodView periodView = new Models.ResolvedPeriodView(
                preset == null || preset.isBlank() ? "this_week" : preset,
                period.kind(), period.start(), period.end(), period.label(), period.fileStem()
        );
        Models.ReportCurrent current = new Models.ReportCurrent(
                latest != null,
                latest != null && !latest.fingerprint().equals(preview.fingerprint()),
                latest != null && latest.fingerprint().equals(preview.fingerprint()),
                latest == null ? null : latest.id(),
                latest == null ? null : latest.version()
        );
        return new Models.ReportPreviewView(periodView, preview, current, versions);
    }

    public Models.ReportRecord latestReport(String kind, String start, String end) {
        List<Models.ReportRecord> rows = jdbc.query(
                "SELECT * FROM reports WHERE kind = ? AND period_start = ? AND period_end = ? ORDER BY version DESC LIMIT 1",
                this::mapReport, kind, start, end
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    private ReportMeta latestReportMeta(String kind, String start, String end) {
        List<ReportMeta> rows = jdbc.query(
                "SELECT id, version, finalized_at, fingerprint, file_path FROM reports"
                        + " WHERE kind = ? AND period_start = ? AND period_end = ? ORDER BY version DESC LIMIT 1",
                (rs, rowNum) -> new ReportMeta(rs.getString("id"), rs.getInt("version"),
                        rs.getString("finalized_at"), rs.getString("fingerprint"), rs.getString("file_path")),
                kind, start, end
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<ReportMeta> listReportMetasForPeriod(String kind, String start, String end) {
        return jdbc.query(
                "SELECT id, version, finalized_at, fingerprint, file_path FROM reports"
                        + " WHERE kind = ? AND period_start = ? AND period_end = ? ORDER BY version DESC",
                (rs, rowNum) -> new ReportMeta(rs.getString("id"), rs.getInt("version"),
                        rs.getString("finalized_at"), rs.getString("fingerprint"), rs.getString("file_path")),
                kind, start, end
        );
    }

    public Models.ReportRecord getReport(String id) {
        List<Models.ReportRecord> rows = jdbc.query("SELECT * FROM reports WHERE id = ?", this::mapReport, id);
        if (rows.isEmpty()) {
            throw new NotFoundException("报告不存在");
        }
        return rows.get(0);
    }

    @Transactional
    public Models.ReportRecord finalizeReport(Models.ResolvedPeriod period, String timeZone, String expectedFingerprint) {
        Models.ReportPayload preview = computeReport(period, timeZone);
        if (expectedFingerprint != null && !expectedFingerprint.isBlank()
                && !expectedFingerprint.equals(preview.fingerprint())) {
            throw new ConflictException("记录在预览后发生了变化，请重新预览确认后再定稿");
        }
        Models.ReportRecord latest = latestReport(period.kind(), period.start(), period.end());
        if (latest != null && latest.fingerprint().equals(preview.fingerprint())) {
            return latest;
        }
        int version = (latest == null ? 0 : latest.version()) + 1;
        String id = UUID.randomUUID().toString();
        String markdown = renderReportMarkdown(preview, version);
        String relativeFile = period.kind() + "/" + period.fileStem() + (version > 1 ? "-v" + version : "") + ".md";
        Path absoluteFile = reportDir.resolve(relativeFile).normalize();
        try {
            Files.createDirectories(absoluteFile.getParent());
            Files.writeString(absoluteFile, markdown, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("无法写入报告文件: " + absoluteFile, ex);
        }
        String now = time.nowIso();
        try {
            jdbc.update(
                    "INSERT INTO reports (id, kind, period_start, period_end, version, generated_at, finalized_at, fingerprint, payload_json, markdown, file_path) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, period.kind(), period.start(), period.end(), version, preview.generatedAt(), now,
                    preview.fingerprint(), json.writeValueAsString(preview), markdown, relativeFile
            );
        } catch (Exception ex) {
            if (ex instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("无法保存报告", ex);
        }
        return getReport(id);
    }

    private Models.ReportRecord mapReport(ResultSet rs, int rowNum) throws SQLException {
        try {
            Models.ReportPayload payload = json.readValue(rs.getString("payload_json"), Models.ReportPayload.class);
            return new Models.ReportRecord(
                    rs.getString("id"), rs.getString("kind"), rs.getString("period_start"),
                    rs.getString("period_end"), rs.getInt("version"), rs.getString("generated_at"),
                    rs.getString("finalized_at"), rs.getString("fingerprint"), payload,
                    rs.getString("markdown"), rs.getString("file_path")
            );
        } catch (Exception ex) {
            throw new IllegalStateException("报告数据损坏: " + rs.getString("id"), ex);
        }
    }
}
