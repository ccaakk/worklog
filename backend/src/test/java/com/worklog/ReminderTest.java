package com.worklog;

import com.jayway.jsonpath.JsonPath;
import com.worklog.domain.ConflictException;
import com.worklog.domain.DomainException;
import com.worklog.domain.Models;
import com.worklog.domain.NotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReminderTest extends IntegrationTestBase {
    /** 2026-12-17 18:00 Asia/Shanghai (a Thursday). */
    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    private String bearer() {
        return "Bearer " + tokens.token();
    }

    private Models.ReminderInput input(String text, String remindAt) {
        return new Models.ReminderInput(text, remindAt, null, null, null);
    }

    private Models.ReminderInput input(String text, String remindAt, String repeatKind, Integer weekday, Integer day) {
        return new Models.ReminderInput(text, remindAt, repeatKind, weekday, day);
    }

    @Test
    void createsOneShotAndValidatesInput() {
        Models.ReminderView created = reminders.create(
                input("  给王工回电话  ", "2026-12-17T18:05:00+08:00"), NOW, "web");
        assertEquals("给王工回电话", created.text());
        assertEquals("2026-12-17T10:05:00.000Z", created.remindAt());
        assertEquals("none", created.repeatKind());
        assertNull(created.repeatWeekday());
        assertNull(created.repeatDay());
        assertEquals("18:05", created.timeOfDay());
        assertEquals("pending", created.status());
        assertEquals("web", created.source());
        assertNull(created.firedForAt());
        assertNull(created.firedAt());
        assertNull(created.acknowledgedAt());
        assertNull(created.snoozeUntil());
        assertEquals("2026-12-17T10:00:00.000Z", created.createdAt());

        String future = "2026-12-17T18:10:00+08:00";
        assertThrows(DomainException.class, () -> reminders.create(input("   ", future), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("a".repeat(501), future), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("x", future, "yearly", null, null), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("x", future, "weekly", null, null), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("x", future, "weekly", 8, null), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("x", future, "monthly", null, 0), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("x", future, "monthly", null, 32), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("x", "明天下午三点"), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(
                input("x", "2026-12-17T17:59:00+08:00"), NOW, "web"));
        assertThrows(DomainException.class, () -> reminders.create(input("x", future), NOW, "unknown"));

        // A time inside the current minute is still accepted.
        Models.ReminderView nowMinute = reminders.create(
                input("当前分钟", "2026-12-17T18:00:00+08:00"), NOW, "web");
        assertEquals("2026-12-17T10:00:00.000Z", nowMinute.remindAt());
        assertEquals(2, reminders.list(false).size());
    }

    @Test
    void naiveLocalTimeUsesConfiguredZone() {
        Models.ReminderView naive = reminders.create(input("本地时间", "2026-12-19T15:00"), NOW, "web");
        assertEquals("2026-12-19T07:00:00.000Z", naive.remindAt());
        assertEquals("15:00", naive.timeOfDay());

        Models.ReminderView offset = reminders.create(
                input("带偏移", "2026-12-19T15:00:00+08:00"), NOW, "web");
        assertEquals(naive.remindAt(), offset.remindAt());
        assertEquals("15:00", offset.timeOfDay());

        Models.ReminderView utc = reminders.create(
                input("UTC 时间", "2026-12-19T02:00:00Z"), NOW, "web");
        assertEquals("2026-12-19T02:00:00.000Z", utc.remindAt());
        assertEquals("10:00", utc.timeOfDay());
    }

    @Test
    void firesOneShotOnceAndAckCompletesIt() {
        Models.ReminderView r = reminders.create(
                input("一次性提醒", "2026-12-17T18:05:00+08:00", "none", null, null), NOW, "web");
        assertTrue(reminders.fireDue(Instant.parse("2026-12-17T10:04:59Z")).isEmpty());

        List<Models.ReminderView> fired = reminders.fireDue(Instant.parse("2026-12-17T10:05:00Z"));
        assertEquals(1, fired.size());
        Models.ReminderView ringing = fired.get(0);
        assertEquals("2026-12-17T10:05:00.000Z", ringing.firedForAt());
        assertEquals("2026-12-17T10:05:00.000Z", ringing.firedAt());
        assertNull(ringing.acknowledgedAt());
        assertEquals("2026-12-17T10:05:00.000Z", ringing.remindAt());

        assertTrue(reminders.fireDue(Instant.parse("2026-12-17T10:06:00Z")).isEmpty());
        assertEquals(1, reminders.due().size());

        Models.ReminderView acked = reminders.ack(r.id(), Instant.parse("2026-12-17T10:06:00Z"));
        assertEquals("done", acked.status());
        assertNotNull(acked.acknowledgedAt());
        assertTrue(reminders.due().isEmpty());
        assertTrue(reminders.list(false).isEmpty());
        assertTrue(reminders.fireDue(Instant.parse("2026-12-18T10:06:00Z")).isEmpty());
    }

    @Test
    void dailyFiresEveryOccurrenceAndAckKeepsSeries() {
        Models.ReminderView r = reminders.create(
                input("每日站会", "2026-12-17T18:05:00+08:00", "daily", null, null), NOW, "web");

        List<Models.ReminderView> first = reminders.fireDue(Instant.parse("2026-12-17T10:05:00Z"));
        assertEquals(1, first.size());
        assertEquals("2026-12-17T10:05:00.000Z", first.get(0).firedForAt());
        assertEquals("2026-12-18T10:05:00.000Z", first.get(0).remindAt());

        Models.ReminderView acked = reminders.ack(r.id(), Instant.parse("2026-12-17T10:06:00Z"));
        assertEquals("pending", acked.status());
        assertNotNull(acked.acknowledgedAt());
        assertEquals("2026-12-18T10:05:00.000Z", acked.remindAt());
        assertTrue(reminders.due().isEmpty());

        assertTrue(reminders.fireDue(Instant.parse("2026-12-18T10:04:59Z")).isEmpty());
        List<Models.ReminderView> second = reminders.fireDue(Instant.parse("2026-12-18T10:05:00Z"));
        assertEquals(1, second.size());
        assertEquals("2026-12-18T10:05:00.000Z", second.get(0).firedForAt());
        assertEquals("2026-12-19T10:05:00.000Z", second.get(0).remindAt());
        assertNull(second.get(0).acknowledgedAt());

        // Left unacknowledged, the next day still rings again.
        List<Models.ReminderView> third = reminders.fireDue(Instant.parse("2026-12-19T10:05:00Z"));
        assertEquals(1, third.size());
        assertEquals("2026-12-19T10:05:00.000Z", third.get(0).firedForAt());
        assertEquals("2026-12-20T10:05:00.000Z", third.get(0).remindAt());
    }

    @Test
    void weeklyHonoursFirstOccurrenceThenUsesRepeatWeekday() {
        // Thursday 18:00 local; first occurrence is Friday 09:00 (not a Monday).
        Models.ReminderView r = reminders.create(
                input("每周复盘", "2026-12-18T09:00:00+08:00", "weekly", 1, null), NOW, "web");
        assertEquals("2026-12-18T01:00:00.000Z", r.remindAt());
        assertEquals(1, r.repeatWeekday().intValue());

        List<Models.ReminderView> fired = reminders.fireDue(Instant.parse("2026-12-18T01:00:00Z"));
        assertEquals(1, fired.size());
        assertEquals("2026-12-21T01:00:00.000Z", fired.get(0).remindAt());

        // Requested time already past -> roll forward to the next matching weekday.
        Models.ReminderView rolled = reminders.create(
                input("每周三同步", "2026-12-16T09:00:00+08:00", "weekly", 3, null), NOW, "web");
        assertEquals("2026-12-23T01:00:00.000Z", rolled.remindAt());
        assertEquals("09:00", rolled.timeOfDay());
    }

    @Test
    void monthlyClampsAndRollsForward() {
        Models.ReminderView jan31 = reminders.create(
                input("月末结算", "2027-01-31T09:00:00+08:00", "monthly", null, 31), NOW, "web");
        assertEquals("2027-01-31T01:00:00.000Z", jan31.remindAt());

        List<Models.ReminderView> f1 = reminders.fireDue(Instant.parse("2027-01-31T01:00:00Z"));
        assertEquals(1, f1.size());
        assertEquals("2027-02-28T01:00:00.000Z", f1.get(0).remindAt());

        List<Models.ReminderView> f2 = reminders.fireDue(Instant.parse("2027-02-28T01:00:00Z"));
        assertEquals(1, f2.size());
        assertEquals("2027-03-31T01:00:00.000Z", f2.get(0).remindAt());

        Models.ReminderView past = reminders.create(
                input("每月 5 号", "2026-12-05T09:00:00+08:00", "monthly", null, 5), NOW, "web");
        assertEquals("2027-01-05T01:00:00.000Z", past.remindAt());

        Instant jan31Morning = Instant.parse("2027-01-31T02:00:00Z"); // 10:00 local
        Models.ReminderView rolledDay5 = reminders.create(
                input("每月 5 号", "2027-01-05T09:00:00+08:00", "monthly", null, 5), jan31Morning, "web");
        assertEquals("2027-02-05T01:00:00.000Z", rolledDay5.remindAt());

        Models.ReminderView rolled31 = reminders.create(
                input("每月 31 号", "2027-01-31T09:00:00+08:00", "monthly", null, 31), jan31Morning, "web");
        assertEquals("2027-02-28T01:00:00.000Z", rolled31.remindAt());
    }

    @Test
    void missedOccurrencesFireOnceAndSkipAhead() {
        Instant now0 = Instant.parse("2026-12-14T10:00:00Z"); // Monday 18:00 local
        Models.ReminderView daily = reminders.create(
                input("每日站会", "2026-12-14T18:05:00+08:00", "daily", null, null), now0, "web");
        Models.ReminderView once = reminders.create(
                input("一次性", "2026-12-14T18:05:00+08:00", "none", null, null), now0, "web");

        Instant late = Instant.parse("2026-12-17T11:00:00Z");
        List<Models.ReminderView> fired = reminders.fireDue(late);
        assertEquals(2, fired.size());
        Map<String, Models.ReminderView> byId = fired.stream()
                .collect(Collectors.toMap(Models.ReminderView::id, view -> view));

        Models.ReminderView dailyFired = byId.get(daily.id());
        assertEquals("2026-12-14T10:05:00.000Z", dailyFired.firedForAt());
        assertEquals("2026-12-18T10:05:00.000Z", dailyFired.remindAt());

        Models.ReminderView onceFired = byId.get(once.id());
        assertEquals("2026-12-14T10:05:00.000Z", onceFired.firedForAt());
        assertEquals("2026-12-14T10:05:00.000Z", onceFired.remindAt());
        assertEquals("pending", onceFired.status());

        assertTrue(reminders.fireDue(late).isEmpty());
    }

    @Test
    void snoozeRingsAgainWithoutMovingSchedule() {
        Models.ReminderView r = reminders.create(
                input("每日站会", "2026-12-17T18:05:00+08:00", "daily", null, null), NOW, "web");
        assertEquals(1, reminders.fireDue(Instant.parse("2026-12-17T10:05:00Z")).size());

        Models.ReminderView snoozed = reminders.snooze(r.id(), 10, Instant.parse("2026-12-17T10:05:30Z"));
        assertEquals("2026-12-17T10:15:30.000Z", snoozed.snoozeUntil());
        assertEquals("2026-12-17T10:05:30.000Z", snoozed.acknowledgedAt());
        assertEquals("2026-12-18T10:05:00.000Z", snoozed.remindAt());
        assertEquals("pending", snoozed.status());
        assertTrue(reminders.due().isEmpty());

        assertTrue(reminders.fireDue(Instant.parse("2026-12-17T10:10:00Z")).isEmpty());
        List<Models.ReminderView> refired = reminders.fireDue(Instant.parse("2026-12-17T10:15:30Z"));
        assertEquals(1, refired.size());
        Models.ReminderView ringing = refired.get(0);
        assertEquals("2026-12-17T10:05:00.000Z", ringing.firedForAt());
        assertEquals("2026-12-17T10:15:30.000Z", ringing.firedAt());
        assertNull(ringing.snoozeUntil());
        assertNull(ringing.acknowledgedAt());
        assertEquals("2026-12-18T10:05:00.000Z", ringing.remindAt());
        assertEquals(1, reminders.due().size());
        assertTrue(reminders.fireDue(Instant.parse("2026-12-17T10:15:30Z")).isEmpty());

        Models.ReminderView acked = reminders.ack(r.id(), Instant.parse("2026-12-17T10:16:00Z"));
        assertNotNull(acked.acknowledgedAt());
        assertEquals("2026-12-18T10:05:00.000Z", acked.remindAt());
        assertTrue(reminders.due().isEmpty());
    }

    @Test
    void snoozeAcrossMonthBoundaryKeepsSchedule() {
        Models.ReminderView r = reminders.create(
                input("月末结算", "2027-01-31T23:55:00+08:00", "monthly", null, 31),
                Instant.parse("2027-01-30T00:00:00Z"), "web");
        List<Models.ReminderView> fired = reminders.fireDue(Instant.parse("2027-01-31T15:55:00Z"));
        assertEquals(1, fired.size());
        assertEquals("2027-02-28T15:55:00.000Z", fired.get(0).remindAt());

        reminders.snooze(r.id(), 10, Instant.parse("2027-01-31T16:00:00Z"));
        List<Models.ReminderView> refired = reminders.fireDue(Instant.parse("2027-01-31T16:10:00Z"));
        assertEquals(1, refired.size());
        assertEquals("2027-01-31T15:55:00.000Z", refired.get(0).firedForAt());
        assertEquals("2027-02-28T15:55:00.000Z", refired.get(0).remindAt());

        Models.ReminderView acked = reminders.ack(r.id(), Instant.parse("2027-01-31T16:11:00Z"));
        assertEquals("2027-02-28T15:55:00.000Z", acked.remindAt());
    }

    @Test
    void snoozeRejectsBadStateAndMinutes() {
        Models.ReminderView r = reminders.create(
                input("一次性", "2026-12-17T18:05:00+08:00", "none", null, null), NOW, "web");
        assertThrows(DomainException.class, () -> reminders.snooze(r.id(), 10, NOW));

        reminders.fireDue(Instant.parse("2026-12-17T10:05:00Z"));
        Instant ringNow = Instant.parse("2026-12-17T10:06:00Z");
        assertThrows(DomainException.class, () -> reminders.snooze(r.id(), 0, ringNow));
        assertThrows(DomainException.class, () -> reminders.snooze(r.id(), -5, ringNow));
        assertThrows(DomainException.class, () -> reminders.snooze(r.id(), 1441, ringNow));

        Models.ReminderView acked = reminders.ack(r.id(), ringNow);
        assertEquals("done", acked.status());
        assertThrows(ConflictException.class, () -> reminders.snooze(r.id(), 10, ringNow));
        assertThrows(ConflictException.class, () -> reminders.ack(r.id(), ringNow));

        Models.ReminderView daily = reminders.create(
                input("每日", "2026-12-17T18:10:00+08:00", "daily", null, null), NOW, "web");
        assertEquals(1, reminders.fireDue(Instant.parse("2026-12-17T10:10:00Z")).size());
        reminders.ack(daily.id(), Instant.parse("2026-12-17T10:10:30Z"));
        assertThrows(ConflictException.class,
                () -> reminders.snooze(daily.id(), 10, Instant.parse("2026-12-17T10:11:00Z")));

        Models.ReminderView cancelled = reminders.create(
                input("取消的", "2026-12-17T18:20:00+08:00", "none", null, null), NOW, "web");
        reminders.cancel(cancelled.id(), ringNow);
        assertThrows(ConflictException.class, () -> reminders.snooze(cancelled.id(), 10, ringNow));
        assertThrows(ConflictException.class, () -> reminders.done(cancelled.id(), ringNow));

        assertThrows(NotFoundException.class, () -> reminders.ack("missing", NOW));
        assertThrows(NotFoundException.class, () -> reminders.snooze("missing", 10, NOW));
        assertThrows(NotFoundException.class, () -> reminders.done("missing", NOW));
        assertThrows(NotFoundException.class, () -> reminders.cancel("missing", NOW));
    }

    @Test
    void doneAndCancelEndSeries() {
        Models.ReminderView r = reminders.create(
                input("每日站会", "2026-12-17T18:05:00+08:00", "daily", null, null), NOW, "web");
        Models.ReminderView done = reminders.done(r.id(), NOW);
        assertEquals("done", done.status());
        assertNotNull(done.acknowledgedAt());
        assertEquals("done", reminders.done(r.id(), NOW).status());
        assertTrue(reminders.fireDue(Instant.parse("2026-12-18T10:05:00Z")).isEmpty());
        assertThrows(ConflictException.class, () -> reminders.cancel(r.id(), NOW));
        assertTrue(reminders.list(false).isEmpty());
        assertEquals(1, reminders.list(true).size());

        Models.ReminderView c = reminders.create(
                input("要取消的", "2026-12-17T18:06:00+08:00", "none", null, null), NOW, "web");
        Models.ReminderView cancelled = reminders.cancel(c.id(), NOW);
        assertEquals("cancelled", cancelled.status());
        assertEquals("cancelled", reminders.cancel(c.id(), NOW).status());
        assertThrows(ConflictException.class, () -> reminders.done(c.id(), NOW));
        assertThrows(ConflictException.class, () -> reminders.ack(c.id(), NOW));
        assertTrue(reminders.fireDue(Instant.parse("2026-12-17T10:06:00Z")).isEmpty());
    }

    @Test
    void webAndAgentEndpointsShareShape() throws Exception {
        String future = time.localOffsetIso(Instant.now().plus(2, ChronoUnit.HOURS));

        Map<String, Object> bodyA = new LinkedHashMap<>();
        bodyA.put("text", "给王工回电话");
        bodyA.put("remind_at", future);
        MvcResult createdA = mockMvc.perform(post("/api/reminders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(bodyA)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reminder.source").value("web"))
                .andExpect(jsonPath("$.reminder.status").value("pending"))
                .andExpect(jsonPath("$.reminder.repeat_kind").value("none"))
                .andExpect(jsonPath("$.reminder.text").value("给王工回电话"))
                .andReturn();
        String idA = JsonPath.read(createdA.getResponse().getContentAsString(), "$.reminder.id");

        Map<String, Object> bodyB = new LinkedHashMap<>();
        bodyB.put("text", "claude 加的提醒");
        bodyB.put("remind_at", future);
        bodyB.put("repeat_kind", "weekly");
        bodyB.put("repeat_weekday", 5);

        mockMvc.perform(get("/api/agent/reminders"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/agent/reminders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(bodyB)))
                .andExpect(status().isUnauthorized());

        MvcResult createdB = mockMvc.perform(post("/api/agent/reminders")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(bodyB)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reminder.source").value("agent"))
                .andExpect(jsonPath("$.reminder.repeat_kind").value("weekly"))
                .andExpect(jsonPath("$.reminder.repeat_weekday").value(5))
                .andReturn();
        String idB = JsonPath.read(createdB.getResponse().getContentAsString(), "$.reminder.id");

        assertEquals(2, reminders.fireDue(Instant.now().plus(3, ChronoUnit.HOURS)).size());
        mockMvc.perform(get("/api/reminders/due"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders.length()").value(2));

        mockMvc.perform(post("/api/reminders/" + idA + "/snooze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"minutes\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminder.snooze_until").isString())
                .andExpect(jsonPath("$.reminder.acknowledged_at").isString());
        mockMvc.perform(get("/api/reminders/due"))
                .andExpect(jsonPath("$.reminders.length()").value(1))
                .andExpect(jsonPath("$.reminders[0].id").value(idB));

        mockMvc.perform(post("/api/agent/reminders/" + idB + "/ack")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminder.status").value("pending"))
                .andExpect(jsonPath("$.reminder.acknowledged_at").isString());
        mockMvc.perform(get("/api/reminders/due"))
                .andExpect(jsonPath("$.reminders.length()").value(0));

        mockMvc.perform(post("/api/reminders/" + idA + "/done"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminder.status").value("done"));

        Map<String, Object> bodyC = new LinkedHashMap<>();
        bodyC.put("text", "会取消的提醒");
        bodyC.put("remind_at", future);
        MvcResult createdC = mockMvc.perform(post("/api/reminders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(bodyC)))
                .andExpect(status().isCreated())
                .andReturn();
        String idC = JsonPath.read(createdC.getResponse().getContentAsString(), "$.reminder.id");
        mockMvc.perform(post("/api/reminders/" + idC + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminder.status").value("cancelled"));

        MvcResult createdD = mockMvc.perform(post("/api/agent/reminders")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(bodyC)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reminder.source").value("agent"))
                .andReturn();
        String idD = JsonPath.read(createdD.getResponse().getContentAsString(), "$.reminder.id");
        mockMvc.perform(post("/api/agent/reminders/" + idD + "/cancel")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminder.status").value("cancelled"));

        mockMvc.perform(get("/api/reminders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.now").isString())
                .andExpect(jsonPath("$.reminders.length()").value(1))
                .andExpect(jsonPath("$.reminders[0].id").value(idB));
        mockMvc.perform(get("/api/reminders").param("all", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders.length()").value(4));
        mockMvc.perform(get("/api/agent/reminders").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders.length()").value(1))
                .andExpect(jsonPath("$.reminders[0].id").value(idB));

        mockMvc.perform(post("/api/reminders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"x\",\"remind_at\":\"不是时间\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
        mockMvc.perform(post("/api/reminders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"\",\"remind_at\":\"" + future + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/reminders/does-not-exist/ack"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/reminders/does-not-exist/snooze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"minutes\":10}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void statusExposesLocalNowWithOffset() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app").value("worklog-agent"))
                .andExpect(jsonPath("$.today").isString())
                .andExpect(jsonPath("$.now").isString())
                .andExpect(jsonPath("$.pending_notes").exists())
                .andReturn();
        String now = JsonPath.read(result.getResponse().getContentAsString(), "$.now");
        OffsetDateTime parsed = OffsetDateTime.parse(now);
        assertEquals("+08:00", parsed.getOffset().getId());
    }

    @Test
    void backupJsonExportsReminders() throws Exception {
        Models.ReminderView r = reminders.create(
                input("备份里的提醒", "2099-01-01T09:00:00+08:00"), NOW, "web");
        MvcResult result = mockMvc.perform(get("/api/backup/json"))
                .andExpect(status().isOk())
                .andReturn();
        String exported = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(exported.contains("\"reminders\""));
        assertTrue(exported.contains(r.id()));
        assertTrue(exported.contains("备份里的提醒"));
    }
}
