package com.worklog.domain;

import com.worklog.config.WorklogProperties;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.WeekFields;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
public class TimeService {
    private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final DateTimeFormatter ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneId.of("UTC"));

    private final String timeZone;
    private final ZoneId zone;

    public TimeService(WorklogProperties properties) {
        this.timeZone = properties.effectiveTimeZone();
        this.zone = ZoneId.of(this.timeZone);
    }

    public String timeZone() {
        return timeZone;
    }

    public String today() {
        return LocalDate.now(zone).toString();
    }

    public String localDate(Instant instant) {
        return instant.atZone(zone).toLocalDate().toString();
    }

    public String nowIso() {
        return formatIso(Instant.now());
    }

    public ZonedDateTime zoned(Instant instant) {
        return instant.atZone(zone);
    }

    public Instant toInstant(LocalDateTime localDateTime) {
        return localDateTime.atZone(zone).toInstant();
    }

    /** Local time with offset, second precision, e.g. 2026-12-18T09:45:12+08:00. */
    public String localOffsetIso(Instant instant) {
        return OffsetDateTime.ofInstant(instant.truncatedTo(ChronoUnit.SECONDS), zone)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    public static String formatIso(Instant instant) {
        return ISO_MILLIS.format(instant);
    }

    public static boolean isDateString(String value) {
        if (value == null || !DATE_PATTERN.matcher(value).matches()) {
            return false;
        }
        try {
            LocalDate.parse(value);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    public static LocalDate parseDate(String value) {
        if (!isDateString(value)) {
            throw new DomainException("日期格式应为 YYYY-MM-DD");
        }
        return LocalDate.parse(value);
    }

    public static String addDays(String date, int days) {
        return parseDate(date).plusDays(days).toString();
    }

    public static String addMonths(String date, int months) {
        return parseDate(date).withDayOfMonth(1).plusMonths(months).toString();
    }

    /** Monday-based weekday, 0 = Monday. */
    public static int weekdayMonday0(String date) {
        return parseDate(date).getDayOfWeek().getValue() - 1;
    }

    public static String[] weekRange(String date) {
        String start = addDays(date, -weekdayMonday0(date));
        return new String[]{start, addDays(start, 7)};
    }

    public static String[] monthRange(String date) {
        String start = date.substring(0, 7) + "-01";
        return new String[]{start, addMonths(start, 1)};
    }

    public static int[] isoWeek(String date) {
        LocalDate value = parseDate(date);
        int year = value.get(IsoFields.WEEK_BASED_YEAR);
        int week = value.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        return new int[]{year, week};
    }

    public static String shortDate(String date) {
        LocalDate value = parseDate(date);
        return value.getMonthValue() + "月" + value.getDayOfMonth() + "日";
    }

    public static String fullDate(String date) {
        LocalDate value = parseDate(date);
        return value.getYear() + "年" + value.getMonthValue() + "月" + value.getDayOfMonth() + "日";
    }

    public static Models.ResolvedPeriod resolvePeriod(String preset, String today, String customStart, String customEnd) {
        String mode = preset == null || preset.isBlank() ? "this_week" : preset;
        switch (mode) {
            case "custom" -> {
                String start = customStart == null ? "" : customStart;
                String end = customEnd == null ? "" : customEnd;
                if (!isDateString(start) || !isDateString(end) || start.compareTo(end) >= 0) {
                    throw new DomainException("自定义日期范围无效：开始日期必须早于结束日期");
                }
                String lastDay = addDays(end, -1);
                return new Models.ResolvedPeriod(
                        "custom",
                        start,
                        end,
                        fullDate(start) + "至" + fullDate(lastDay),
                        start + "_" + lastDay
                );
            }
            case "this_week", "last_week" -> {
                String anchor = mode.equals("last_week") ? addDays(today, -7) : today;
                String[] range = weekRange(anchor);
                int[] iso = isoWeek(range[0]);
                String week = String.format(Locale.ROOT, "%02d", iso[1]);
                return new Models.ResolvedPeriod(
                        "weekly",
                        range[0],
                        range[1],
                        iso[0] + "年第" + iso[1] + "周（" + shortDate(range[0]) + "–" + shortDate(addDays(range[1], -1)) + "）",
                        iso[0] + "-W" + week
                );
            }
            case "this_month", "last_month" -> {
                String anchor = mode.equals("last_month") ? addMonths(today, -1) : today;
                String[] range = monthRange(anchor);
                String year = range[0].substring(0, 4);
                String month = range[0].substring(5, 7);
                return new Models.ResolvedPeriod(
                        "monthly",
                        range[0],
                        range[1],
                        year + "年" + Integer.parseInt(month) + "月",
                        year + "-" + month
                );
            }
            default -> throw new DomainException("日期范围类型无法识别");
        }
    }

    public static String weekdayName(String date) {
        DayOfWeek day = parseDate(date).getDayOfWeek();
        return switch (day) {
            case SUNDAY -> "星期日";
            case MONDAY -> "星期一";
            case TUESDAY -> "星期二";
            case WEDNESDAY -> "星期三";
            case THURSDAY -> "星期四";
            case FRIDAY -> "星期五";
            case SATURDAY -> "星期六";
        };
    }
}
