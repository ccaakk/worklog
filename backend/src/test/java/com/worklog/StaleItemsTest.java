package com.worklog;

import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
