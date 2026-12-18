package com.worklog.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reminders live in their own table and never touch notes/items. Every state change is a single guarded
 * UPDATE (no surrounding transaction) so the scheduler thread and web requests cannot race or hit
 * SQLite lock-upgrade failures.
 */
@Service
public class ReminderService {
    public static final List<String> REPEAT_KINDS = List.of("none", "daily", "weekly", "monthly");
    public static final int MAX_TEXT_CHARS = 500;
    public static final int MAX_SNOOZE_MINUTES = 1440;

    private static final Set<String> SOURCES = Set.of("web", "agent");
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final String COLUMNS = "id, text, remind_at, repeat_kind, repeat_weekday, repeat_day, time_of_day, "
            + "status, fired_for_at, fired_at, acknowledged_at, snooze_until, created_at, updated_at, source";

    private final JdbcTemplate jdbc;
    private final TimeService time;

    public ReminderService(JdbcTemplate jdbc, TimeService time) {
        this.jdbc = jdbc;
        this.time = time;
    }

    private record ReminderRow(
            String id, String text, String remindAt, String repeatKind, Integer repeatWeekday, Integer repeatDay,
            String timeOfDay, String status, String firedForAt, String firedAt, String acknowledgedAt,
            String snoozeUntil, String createdAt, String updatedAt, String source
    ) {
        Models.ReminderView view() {
            return new Models.ReminderView(id, text, remindAt, repeatKind, repeatWeekday, repeatDay, timeOfDay,
                    status, firedForAt, firedAt, acknowledgedAt, snoozeUntil, createdAt, updatedAt, source);
        }
    }

    public List<Models.ReminderView> list(boolean includeArchived) {
        String sql = includeArchived
                ? "SELECT " + COLUMNS + " FROM reminders "
                + "ORDER BY CASE status WHEN 'pending' THEN 0 ELSE 1 END, remind_at, updated_at DESC, id"
                : "SELECT " + COLUMNS + " FROM reminders WHERE status = 'pending' ORDER BY remind_at, created_at, id";
        return jdbc.query(sql, (rs, rowNum) -> mapRow(rs).view());
    }

    /** Reminders whose popup is still waiting for 知道了 / 稍后提醒 / 完成. */
    public List<Models.ReminderView> due() {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM reminders WHERE status = 'pending' "
                        + "AND fired_for_at IS NOT NULL AND acknowledged_at IS NULL ORDER BY fired_for_at, id",
                (rs, rowNum) -> mapRow(rs).view()
        );
    }

    public Models.ReminderView create(Models.ReminderInput input, Instant now, String source) {
        if (source == null || !SOURCES.contains(source)) {
            throw new DomainException("提醒来源无法识别");
        }
        String text = input.text() == null ? "" : input.text().trim();
        if (text.isEmpty()) {
            throw new DomainException("提醒内容不能为空");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new DomainException("提醒内容不能超过 " + MAX_TEXT_CHARS + " 字");
        }
        String repeatKind = input.repeatKind() == null || input.repeatKind().isBlank()
                ? "none" : input.repeatKind().trim();
        if (!REPEAT_KINDS.contains(repeatKind)) {
            throw new DomainException("重复规则无法识别");
        }
        Integer repeatWeekday = null;
        Integer repeatDay = null;
        if ("weekly".equals(repeatKind)) {
            if (input.repeatWeekday() == null || input.repeatWeekday() < 1 || input.repeatWeekday() > 7) {
                throw new DomainException("每周提醒需要选择星期（1=周一，7=周日）");
            }
            repeatWeekday = input.repeatWeekday();
        } else if ("monthly".equals(repeatKind)) {
            if (input.repeatDay() == null || input.repeatDay() < 1 || input.repeatDay() > 31) {
                throw new DomainException("每月提醒需要选择日期（1 到 31）");
            }
            repeatDay = input.repeatDay();
        }
        if (input.remindAt() == null || input.remindAt().isBlank()) {
            throw new DomainException("提醒时间不能为空");
        }
        Instant requested = parseRemindAt(input.remindAt().trim());
        String timeOfDay = time.zoned(requested).toLocalTime().format(HH_MM);
        Instant minuteNow = now.truncatedTo(ChronoUnit.MINUTES);
        Instant remindAt;
        if ("none".equals(repeatKind)) {
            if (requested.isBefore(minuteNow)) {
                throw new DomainException("提醒时间已经过去，请选择更晚的时间");
            }
            remindAt = requested;
        } else if (!requested.isBefore(minuteNow)) {
            remindAt = requested;
        } else {
            remindAt = firstFutureOccurrence(repeatKind, repeatWeekday, repeatDay, timeOfDay, minuteNow);
        }

        String id = UUID.randomUUID().toString();
        String nowIso = TimeService.formatIso(now);
        jdbc.update(
                "INSERT INTO reminders (id, text, remind_at, repeat_kind, repeat_weekday, repeat_day, time_of_day, "
                        + "status, fired_for_at, fired_at, acknowledged_at, snooze_until, created_at, updated_at, source) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 'pending', NULL, NULL, NULL, NULL, ?, ?, ?)",
                id, text, TimeService.formatIso(remindAt), repeatKind, repeatWeekday, repeatDay, timeOfDay,
                nowIso, nowIso, source
        );
        return requireView(id);
    }

    /**
     * Marks every due reminder as fired and advances recurring schedules. Only rows actually updated by this
     * call are returned, so the scheduler notifies each occurrence exactly once.
     */
    public List<Models.ReminderView> fireDue(Instant now) {
        String nowIso = TimeService.formatIso(now);
        List<ReminderRow> scheduled = jdbc.query(
                "SELECT " + COLUMNS + " FROM reminders WHERE status = 'pending' AND snooze_until IS NULL "
                        + "AND remind_at <= ? AND (fired_for_at IS NULL OR fired_for_at <> remind_at) "
                        + "ORDER BY remind_at, id",
                (rs, rowNum) -> mapRow(rs), nowIso
        );
        List<ReminderRow> snoozed = jdbc.query(
                "SELECT " + COLUMNS + " FROM reminders WHERE status = 'pending' AND snooze_until IS NOT NULL "
                        + "AND snooze_until <= ? ORDER BY snooze_until, id",
                (rs, rowNum) -> mapRow(rs), nowIso
        );
        List<Models.ReminderView> fired = new ArrayList<>();
        for (ReminderRow row : scheduled) {
            String occurrence = row.remindAt();
            String nextRemindAt = "none".equals(row.repeatKind())
                    ? occurrence
                    : TimeService.formatIso(nextFutureOccurrence(row, Instant.parse(occurrence), now));
            int updated = jdbc.update(
                    "UPDATE reminders SET fired_for_at = ?, fired_at = ?, acknowledged_at = NULL, "
                            + "remind_at = ?, updated_at = ? "
                            + "WHERE id = ? AND status = 'pending' AND snooze_until IS NULL AND remind_at = ? "
                            + "AND (fired_for_at IS NULL OR fired_for_at <> remind_at)",
                    occurrence, nowIso, nextRemindAt, nowIso, row.id(), occurrence
            );
            if (updated == 1) {
                fired.add(requireView(row.id()));
            }
        }
        for (ReminderRow row : snoozed) {
            String occurrence = row.firedForAt() != null ? row.firedForAt() : row.remindAt();
            int updated = jdbc.update(
                    "UPDATE reminders SET fired_for_at = ?, fired_at = ?, acknowledged_at = NULL, "
                            + "snooze_until = NULL, updated_at = ? "
                            + "WHERE id = ? AND status = 'pending' AND snooze_until = ?",
                    occurrence, nowIso, nowIso, row.id(), row.snoozeUntil()
            );
            if (updated == 1) {
                fired.add(requireView(row.id()));
            }
        }
        fired.sort(Comparator.comparing(Models.ReminderView::firedForAt,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return fired;
    }

    /** 知道了: one-shot reminders complete; recurring ones just hide the current popup. */
    public Models.ReminderView ack(String id, Instant now) {
        ReminderRow row = requireRow(id);
        if (!"pending".equals(row.status())) {
            throw new ConflictException("这条提醒已经结束了");
        }
        if (row.firedForAt() == null) {
            return row.view();
        }
        String nowIso = TimeService.formatIso(now);
        if ("none".equals(row.repeatKind())) {
            jdbc.update(
                    "UPDATE reminders SET status = 'done', acknowledged_at = COALESCE(acknowledged_at, ?), "
                            + "snooze_until = NULL, updated_at = ? WHERE id = ? AND status = 'pending'",
                    nowIso, nowIso, id
            );
        } else {
            jdbc.update(
                    "UPDATE reminders SET acknowledged_at = ?, snooze_until = NULL, updated_at = ? "
                            + "WHERE id = ? AND status = 'pending'",
                    nowIso, nowIso, id
            );
        }
        return requireView(id);
    }

    /** Hides the popup and rings again in {@code minutes}; the recurrence schedule (remind_at) is untouched. */
    public Models.ReminderView snooze(String id, int minutes, Instant now) {
        if (minutes < 1 || minutes > MAX_SNOOZE_MINUTES) {
            throw new DomainException("稍后提醒的分钟数应在 1 到 " + MAX_SNOOZE_MINUTES + " 之间");
        }
        ReminderRow row = requireRow(id);
        if (!"pending".equals(row.status())) {
            throw new ConflictException("这条提醒已经结束了");
        }
        if (row.firedForAt() == null) {
            throw new DomainException("提醒还没有触发，不能延后");
        }
        if (row.acknowledgedAt() != null || row.snoozeUntil() != null) {
            throw new ConflictException("这条提醒已经处理过了");
        }
        String nowIso = TimeService.formatIso(now);
        String snoozeUntil = TimeService.formatIso(now.plus(minutes, ChronoUnit.MINUTES));
        int updated = jdbc.update(
                "UPDATE reminders SET acknowledged_at = ?, snooze_until = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'pending' AND fired_for_at IS NOT NULL "
                        + "AND acknowledged_at IS NULL AND snooze_until IS NULL",
                nowIso, snoozeUntil, nowIso, id
        );
        if (updated != 1) {
            throw new ConflictException("这条提醒已经处理过了");
        }
        return requireView(id);
    }

    public Models.ReminderView done(String id, Instant now) {
        ReminderRow row = requireRow(id);
        if ("cancelled".equals(row.status())) {
            throw new ConflictException("已取消的提醒不能再完成");
        }
        if ("done".equals(row.status())) {
            return row.view();
        }
        String nowIso = TimeService.formatIso(now);
        jdbc.update(
                "UPDATE reminders SET status = 'done', acknowledged_at = COALESCE(acknowledged_at, ?), "
                        + "snooze_until = NULL, updated_at = ? WHERE id = ? AND status = 'pending'",
                nowIso, nowIso, id
        );
        return requireView(id);
    }

    public Models.ReminderView cancel(String id, Instant now) {
        ReminderRow row = requireRow(id);
        if ("done".equals(row.status())) {
            throw new ConflictException("已完成的提醒不能再取消");
        }
        if ("cancelled".equals(row.status())) {
            return row.view();
        }
        String nowIso = TimeService.formatIso(now);
        jdbc.update(
                "UPDATE reminders SET status = 'cancelled', snooze_until = NULL, updated_at = ? "
                        + "WHERE id = ? AND status = 'pending'",
                nowIso, id
        );
        return requireView(id);
    }

    private Instant parseRemindAt(String raw) {
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException ignored) {
            // fall through to local datetime
        }
        try {
            return time.toInstant(LocalDateTime.parse(raw));
        } catch (DateTimeParseException ex) {
            throw new DomainException("提醒时间格式应为 YYYY-MM-DDTHH:mm（按配置时区）或带时区的 ISO 时间");
        }
    }

    /** First occurrence at or after {@code minuteNow} matching the repeat rule, used when the requested time is past. */
    private Instant firstFutureOccurrence(String repeatKind, Integer repeatWeekday, Integer repeatDay,
                                          String timeOfDay, Instant minuteNow) {
        LocalTime tod = LocalTime.parse(timeOfDay, HH_MM);
        LocalDate today = time.zoned(minuteNow).toLocalDate();
        LocalDate date = switch (repeatKind) {
            case "daily" -> today;
            case "weekly" -> today.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(repeatWeekday)));
            case "monthly" -> {
                YearMonth month = YearMonth.from(today);
                yield month.atDay(Math.min(repeatDay, month.lengthOfMonth()));
            }
            default -> today;
        };
        Instant candidate = time.toInstant(date.atTime(tod));
        if (!candidate.isBefore(minuteNow)) {
            return candidate;
        }
        LocalDate nextDate = switch (repeatKind) {
            case "daily" -> date.plusDays(1);
            case "weekly" -> date.plusWeeks(1);
            case "monthly" -> {
                YearMonth month = YearMonth.from(date).plusMonths(1);
                yield month.atDay(Math.min(repeatDay, month.lengthOfMonth()));
            }
            default -> date.plusDays(1);
        };
        return time.toInstant(nextDate.atTime(tod));
    }

    /** First occurrence strictly after the given fired occurrence, then skip ahead past {@code now}. */
    private Instant nextFutureOccurrence(ReminderRow row, Instant firedOccurrence, Instant now) {
        Instant next = nextOccurrenceAfter(row, firedOccurrence);
        while (!next.isAfter(now)) {
            next = nextOccurrenceAfter(row, next);
        }
        return next;
    }

    private Instant nextOccurrenceAfter(ReminderRow row, Instant from) {
        LocalDate date = time.zoned(from).toLocalDate();
        LocalTime tod = LocalTime.parse(row.timeOfDay(), HH_MM);
        LocalDate nextDate = switch (row.repeatKind()) {
            case "daily" -> date.plusDays(1);
            case "weekly" -> date.with(TemporalAdjusters.next(DayOfWeek.of(row.repeatWeekday())));
            case "monthly" -> {
                YearMonth month = YearMonth.from(date).plusMonths(1);
                yield month.atDay(Math.min(row.repeatDay(), month.lengthOfMonth()));
            }
            default -> date;
        };
        return time.toInstant(nextDate.atTime(tod));
    }

    private ReminderRow requireRow(String id) {
        List<ReminderRow> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM reminders WHERE id = ?",
                (rs, rowNum) -> mapRow(rs), id
        );
        if (rows.isEmpty()) {
            throw new NotFoundException("提醒不存在");
        }
        return rows.get(0);
    }

    private Models.ReminderView requireView(String id) {
        return requireRow(id).view();
    }

    private ReminderRow mapRow(ResultSet rs) throws SQLException {
        int weekday = rs.getInt("repeat_weekday");
        Integer repeatWeekday = rs.wasNull() ? null : weekday;
        int day = rs.getInt("repeat_day");
        Integer repeatDay = rs.wasNull() ? null : day;
        return new ReminderRow(
                rs.getString("id"),
                rs.getString("text"),
                rs.getString("remind_at"),
                rs.getString("repeat_kind"),
                repeatWeekday,
                repeatDay,
                rs.getString("time_of_day"),
                rs.getString("status"),
                rs.getString("fired_for_at"),
                rs.getString("fired_at"),
                rs.getString("acknowledged_at"),
                rs.getString("snooze_until"),
                rs.getString("created_at"),
                rs.getString("updated_at"),
                rs.getString("source")
        );
    }
}
