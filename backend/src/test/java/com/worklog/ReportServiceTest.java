package com.worklog;

import com.worklog.domain.LedgerService;
import com.worklog.domain.Models;
import com.worklog.domain.TimeService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportServiceTest extends IntegrationTestBase {
    private final Path reportDir = Path.of("target", "test-reports");

    @Test
    void usesMondayToSundayAndHalfOpenRanges() {
        String[] weekRange = TimeService.weekRange("2026-12-17");
        assertEquals("2026-12-14", weekRange[0]);
        assertEquals("2026-12-21", weekRange[1]);
        int[] iso = TimeService.isoWeek("2026-12-14");
        assertEquals(2026, iso[0]);
        assertEquals(51, iso[1]);
        Models.ResolvedPeriod range = TimeService.resolvePeriod("this_week", TODAY, null, null);
        assertEquals("2026-12-14", range.start());
        assertEquals("2026-12-21", range.end());
    }

    @Test
    void putsSundayInThisWeekAndMondayInNextWeek() {
        Models.Item sunday = startItem("周日完成的事", "2026-12-20", "done");
        startItem("下周一完成的事", "2026-12-21", "done");
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(List.of(sunday.id()), report.completed().stream().map(Models.ReportItem::itemId).toList());
        assertEquals(1, report.completed().size());
    }

    @Test
    void countsWorkLoggedLaterButDatedInsideThePeriod() {
        Models.Item item = startItem("接口联调", "2026-12-15", "in_progress", 30);
        // Confirmed after the week ended, but the work happened on Dec 16.
        var late = ledger.updateItem(item.id(), updateInput("2026-12-16", i -> {
            i.progress(70).progressBasis("stated");
            i.summary = "周三补记";
        }), "2026-12-22T09:00:00.000Z");
        assertEquals(70, late.item().progress());
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(70, report.active().get(0).progress());
        assertTrue(report.active().get(0).events().stream().anyMatch(e -> e.occurredOn().equals("2026-12-16")));
    }

    @Test
    void doesNotCountCompletedThenReopenedItemInSamePeriod() {
        Models.Item item = startItem("会反复的事", "2026-12-15", "in_progress", 40);
        record(item.id(), "2026-12-16", input -> {
            input.status("done");
            input.summary = "做完了";
        });
        record(item.id(), "2026-12-17", input -> {
            input.status("in_progress");
            input.summary = "发现还要改";
        });
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(0, report.completed().size());
        assertEquals(1, report.active().size());
        assertEquals(0.0, report.metrics().completionRate(), 0.0001);
    }

    @Test
    void doesNotLetReopenAfterPeriodInvalidateThatPeriod() {
        Models.Item item = startItem("上周完成", "2026-12-15", "in_progress", 40);
        record(item.id(), "2026-12-16", input -> {
            input.status("done");
            input.summary = "完成";
        });
        record(item.id(), "2026-12-22", input -> {
            input.status("in_progress");
            input.summary = "下周又打开";
        });
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(1, report.completed().size());
        assertEquals(0, report.active().size());
        assertEquals(1.0, report.metrics().completionRate(), 0.0001);
    }

    @Test
    void doesNotTreat100PercentAsDone() {
        startItem("只到一百", "2026-12-15", "in_progress", 100);
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(0, report.completed().size());
        assertEquals(1, report.active().size());
        assertEquals(0.0, report.metrics().completionRate(), 0.0001);
    }

    @Test
    void restoresPreCompletionProgressWhenReopened() {
        Models.Item item = startItem("反复修改", "2026-12-15", "in_progress", 65);
        record(item.id(), "2026-12-16", input -> {
            input.status("done");
            input.summary = "完成";
        });
        var reopened = record(item.id(), "2026-12-17", input -> {
            input.status("in_progress");
            input.summary = "重开";
        });
        assertEquals(65, reopened.item().progress());
        assertEquals("stated", reopened.item().progressBasis());
        assertEquals("in_progress", reopened.item().status());
    }

    @Test
    void reportsNotApplicableWhenDenominatorIsZero() {
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(0, report.metrics().denominator());
        assertNull(report.metrics().completionRate());
    }

    @Test
    void listsPlannedDroppedAndNoActivityItemsOutsideTheRate() {
        Models.Item old = startItem("一直挂着", "2026-11-30");
        startItem("打算做", "2026-12-16", "planned");
        Models.Item dropped = startItem("不做了", "2026-12-15");
        record(dropped.id(), "2026-12-16", input -> {
            input.status("dropped");
            input.summary = "取消";
        });
        startItem("本周完成", "2026-12-15", "done");

        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(1.0, report.metrics().completionRate(), 0.0001);
        assertEquals(1, report.metrics().denominator());
        assertEquals("no_activity", reasonFor(report, "一直挂着"));
        assertEquals("planned", reasonFor(report, "打算做"));
        assertEquals("dropped", reasonFor(report, "不做了"));
        assertEquals("no_activity", report.excluded().stream()
                .filter(e -> e.itemId().equals(old.id())).findFirst().orElseThrow().reason());
    }

    private static String reasonFor(Models.ReportPayload report, String title) {
        return report.excluded().stream().filter(e -> e.title().equals(title)).findFirst().orElseThrow().reason();
    }

    @Test
    void keepsAcceptedEstimateLabelAndSeparatesAverages() {
        startItem("联调", "2026-12-15", "in_progress", 70, "confirmed_estimate");
        startItem("文档", "2026-12-15", "in_progress", 40, "stated");
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(1, report.metrics().statedProgress());
        assertEquals(1, report.metrics().estimatedProgress());
        assertEquals(2, report.metrics().knownProgress());
        assertEquals(40.0, report.metrics().avgStated(), 0.0001);
        assertEquals(55.0, report.metrics().avgWithEstimates(), 0.0001);
        assertEquals("confirmed_estimate", report.active().stream()
                .filter(item -> item.title().equals("联调")).findFirst().orElseThrow().progressBasis());
    }

    @Test
    void countsOnlyActiveItemsWithKnownValueInAverageCoverage() {
        startItem("有进度", "2026-12-15", "in_progress", 30);
        startItem("没进度", "2026-12-15");
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(2, report.active().size());
        assertEquals(1, report.metrics().knownProgress());
        assertEquals(30.0, report.metrics().avgStated(), 0.0001);
    }

    @Test
    void deduplicatesItemsAndActivityAfterMerge() {
        Models.Item first = startItem("支付接口", "2026-12-15", "in_progress", 20);
        Models.Item second = startItem("支付接口联调", "2026-12-16", "in_progress", 50);
        assertEquals(2, reports.computeReport(week(), TZ).active().size());
        Models.Item target = ledger.mergeItems(first.id(), second.id(), "2026-12-17", null);
        Models.ReportPayload report = reports.computeReport(week(), TZ);
        assertEquals(1, report.active().size());
        assertEquals(target.id(), report.active().get(0).itemId());
        assertEquals(50, report.active().get(0).progress());
        assertTrue(report.active().get(0).events().stream().anyMatch(e -> e.summary().contains("支付接口")));
    }

    @Test
    void freezesIssuedReportAndCreatesRevisionAfterCorrection() throws Exception {
        Models.Item item = startItem("会被更正的事项", "2026-12-15", "in_progress", 30);
        Models.ReportRecord first = reports.finalizeReport(week(), TZ, null);
        assertEquals(1, first.version());
        Path firstFile = reportDir.resolve(first.filePath());
        assertTrue(Files.exists(firstFile));
        String originalMarkdown = first.markdown();

        record(item.id(), "2026-12-16", input -> {
            input.status("done");
            input.summary = "补记完成";
        });
        Models.ReportRecord again = reports.finalizeReport(week(), TZ, null);
        assertEquals(2, again.version());
        assertNotEquals(first.id(), again.id());
        assertTrue(again.markdown().contains("会被更正的事项"));
        assertTrue(again.markdown().contains("本期完成（1）"));
        assertEquals(originalMarkdown, Files.readString(firstFile, StandardCharsets.UTF_8));
        assertTrue(again.filePath().contains("-v2.md"));
    }

    @Test
    void isIdempotentWhenNothingChangedSinceFinalization() {
        startItem("稳定事项", "2026-12-15");
        Models.ReportRecord first = reports.finalizeReport(week(), TZ, null);
        Models.ReportRecord second = reports.finalizeReport(week(), TZ, null);
        assertEquals(first.id(), second.id());
        assertEquals(1, second.version());
        assertFalse(second.markdown().isBlank());
    }

    @Test
    void buildsMonthReportFromSameEventStream() {
        startItem("月初完成", "2026-12-02", "done");
        startItem("月内推进", "2026-12-16", "in_progress", 50);
        startItem("下月完成", "2027-01-02", "done");
        Models.ReportPayload report = reports.computeReport(month(), TZ);
        assertEquals(List.of("月初完成"), report.completed().stream().map(Models.ReportItem::title).toList());
        assertEquals(List.of("月内推进"), report.active().stream().map(Models.ReportItem::title).toList());
        assertEquals(0.5, report.metrics().completionRate(), 0.0001);
    }

    @Test
    void honorsExpectedFingerprintAndRejectsStalePreview() {
        Models.Item item = startItem("会变化的事项", "2026-12-15");
        String fingerprint = reports.computeReport(week(), TZ).fingerprint();
        record(item.id(), "2026-12-16", input -> input.summary = "又推进了");
        boolean conflicted = false;
        try {
            reports.finalizeReport(week(), TZ, fingerprint);
        } catch (com.worklog.domain.ConflictException ex) {
            conflicted = true;
        }
        assertTrue(conflicted);
    }

    private static LedgerService.UpdateItemInput updateInput(
            String occurredOn, java.util.function.Consumer<LedgerService.UpdateItemInput> customizer) {
        LedgerService.UpdateItemInput input = new LedgerService.UpdateItemInput();
        input.occurredOn = occurredOn;
        customizer.accept(input);
        return input;
    }
}
