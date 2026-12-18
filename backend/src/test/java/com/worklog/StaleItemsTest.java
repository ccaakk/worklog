package com.worklog;

import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StaleItemsTest extends IntegrationTestBase {
    private String bearer() {
        return "Bearer " + tokens.token();
    }

    @Test
    void listsIdleOpenItemsMostIdleFirstAndHonorsDays() {
        Models.Item older = startItem("另一件更久没动的事", "2026-11-01");
        Models.Item idle = startItem("很久没动的接口改造", "2026-11-20");
        startItem("最近还在推进的事", "2026-12-10");

        Models.StaleResult result = ledger.listStaleItems(14, 20, TODAY);
        assertEquals(List.of(older.id(), idle.id()),
                result.items().stream().map(Models.StaleItem::id).toList());
        assertEquals(46, result.items().get(0).daysIdle());
        assertEquals("2026-11-01", result.items().get(0).lastActiveOn());
        assertEquals("开始 另一件更久没动的事", result.items().get(0).lastSummary());
        assertEquals(27, result.items().get(1).daysIdle());

        assertEquals(1, ledger.listStaleItems(30, 20, TODAY).items().size());
        assertEquals(0, ledger.listStaleItems(60, 20, TODAY).items().size());
        List<Models.StaleItem> capped = ledger.listStaleItems(14, 1, TODAY).items();
        assertEquals(1, capped.size());
        assertEquals(older.id(), capped.get(0).id());
    }

    @Test
    void renameAndClosedStatusesDoNotCountAsStale() {
        Models.Item renamed = startItem("原名", "2026-11-01");
        record(renamed.id(), "2026-12-16", input -> input.title("改了个名"));
        startItem("已经完成的事", "2026-11-01", "done", 100);
        startItem("放弃的事", "2026-11-01", "dropped", null);
        startItem("计划中的事", "2026-11-01", "planned", null);

        Models.StaleResult result = ledger.listStaleItems(14, 20, TODAY);
        assertEquals(List.of(renamed.id()),
                result.items().stream().map(Models.StaleItem::id).toList());
        assertEquals(46, result.items().get(0).daysIdle());

        // A real progress update moves the item out of the stale list.
        record(renamed.id(), "2026-12-15", input -> {
            input.progress(50);
            input.summary = "又有进展了";
        });
        assertEquals(0, ledger.listStaleItems(14, 20, TODAY).items().size());
    }

    @Test
    void asOfReplaysStatusAndActivityAtExclusiveDate() {
        Models.Item idle = startItem("a很久没动的事", "2026-11-01");
        Models.Item laterActive = startItem("后来推进的事", "2026-11-20");
        record(laterActive.id(), "2026-12-10", input -> input.progress(50));
        Models.Item finished = startItem("后来完成的事", "2026-11-01");
        record(finished.id(), "2026-12-16", input -> {
            input.status("done");
            input.summary = "完成了";
        });

        Models.StaleResult asOfDec10 = ledger.listStaleItemsAsOf(14, 20, "2026-12-10");
        assertEquals("2026-12-10", asOfDec10.asOf());
        assertEquals(time.today(), asOfDec10.today());
        // The Dec 10 progress update is outside [.., 2026-12-10), so laterActive is still idle 20 days.
        assertEquals(List.of(idle.id(), finished.id(), laterActive.id()),
                asOfDec10.items().stream().map(Models.StaleItem::id).toList());
        Models.StaleItem finishedAtDec10 = asOfDec10.items().get(1);
        assertEquals(39, finishedAtDec10.daysIdle());
        assertEquals("2026-11-01", finishedAtDec10.lastActiveOn());
        assertEquals("开始 后来完成的事", finishedAtDec10.lastSummary());
        assertEquals("2026-11-01", finishedAtDec10.lastOccurredOn());
        assertNull(finishedAtDec10.createdAt());
        assertNull(finishedAtDec10.updatedAt());

        Models.StaleResult asOfDec11 = ledger.listStaleItemsAsOf(14, 20, "2026-12-11");
        // Dec 10 is before as_of, so laterActive is only 1 day idle and drops out.
        assertEquals(List.of(idle.id(), finished.id()),
                asOfDec11.items().stream().map(Models.StaleItem::id).toList());
        assertEquals(40, asOfDec11.items().get(1).daysIdle());

        Models.StaleResult current = ledger.listStaleItemsAsOf(14, 20, TODAY);
        // finished is done by TODAY; laterActive's Dec 10 update keeps it out of the 14-day list.
        assertEquals(List.of(idle.id()),
                current.items().stream().map(Models.StaleItem::id).toList());
    }

    @Test
    void endpointSupportsAsOfAndValidatesIt() throws Exception {
        Models.Item idle = startItem("很老的一件事", "2026-11-01");
        mockMvc.perform(get("/api/agent/stale").param("as_of", "2026-11-14")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.as_of").value("2026-11-14"))
                .andExpect(jsonPath("$.days").value(14))
                .andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(get("/api/agent/stale").param("as_of", "2026-12-01")
                        .param("days", "14")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.as_of").value("2026-12-01"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(idle.id()))
                .andExpect(jsonPath("$.items[0].days_idle").value(30))
                .andExpect(jsonPath("$.items[0].created_at").value(org.hamcrest.Matchers.nullValue()));
        mockMvc.perform(get("/api/agent/stale").param("as_of", "2026-13-01")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("日期格式应为 YYYY-MM-DD"));
    }

    @Test
    void endpointsExposeTheSameList() throws Exception {
        startItem("很老的一件事", "2026-11-01");
        int idle = (int) (com.worklog.domain.TimeService.parseDate(time.today()).toEpochDay()
                - com.worklog.domain.TimeService.parseDate("2026-11-01").toEpochDay());
        mockMvc.perform(get("/api/stale").param("days", "14"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(14))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].days_idle").value(idle))
                .andExpect(jsonPath("$.items[0].last_active_on").value("2026-11-01"));
        mockMvc.perform(get("/api/agent/stale"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/agent/stale").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(14));
    }
}
