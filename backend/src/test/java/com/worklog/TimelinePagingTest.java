package com.worklog;

import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TimelinePagingTest extends IntegrationTestBase {

    @Test
    void timelinePagesWithCursorWithoutGapsOrDuplicates() {
        Models.Item item = startItem("分页测试", "2026-12-14");
        for (int i = 0; i < 4; i++) {
            int index = i;
            record(item.id(), "2026-12-1" + (5 + index), input -> input.summary = "进展 " + index);
        }

        Models.TimelineView first = ledger.getTimelinePage(item.id(), 2, null);
        assertEquals(5, first.total());
        assertEquals(2, first.events().size());
        assertTrue(first.hasMore());

        List<Long> ids = new ArrayList<>(first.events().stream().map(Models.TimelineEvent::id).toList());
        Models.TimelineView second = ledger.getTimelinePage(item.id(), 2, ids.get(ids.size() - 1));
        assertEquals(5, second.total());
        assertEquals(2, second.events().size());
        assertTrue(second.hasMore());
        ids.addAll(second.events().stream().map(Models.TimelineEvent::id).toList());

        Models.TimelineView third = ledger.getTimelinePage(item.id(), 2, ids.get(ids.size() - 1));
        assertEquals(5, third.total());
        assertEquals(1, third.events().size());
        assertFalse(third.hasMore());
        ids.addAll(third.events().stream().map(Models.TimelineEvent::id).toList());

        Set<Long> distinct = new HashSet<>(ids);
        assertEquals(5, distinct.size(), "pages must not overlap or skip events");
        assertEquals(5, ids.size());
    }

    @Test
    void timelinePageLimitIsClampedAndUnknownCursorIsIgnored() {
        Models.Item item = startItem("钳制测试", "2026-12-14");
        record(item.id(), "2026-12-15", input -> input.summary = "补充");

        Models.TimelineView clampedLow = ledger.getTimelinePage(item.id(), 0, null);
        assertEquals(1, clampedLow.events().size());
        assertTrue(clampedLow.hasMore());

        Models.TimelineView clampedHigh = ledger.getTimelinePage(item.id(), 10000, null);
        assertEquals(2, clampedHigh.events().size());
        assertFalse(clampedHigh.hasMore());

        Models.TimelineView unknownCursor = ledger.getTimelinePage(item.id(), 10, 999999L);
        assertEquals(2, unknownCursor.events().size());
        assertFalse(unknownCursor.hasMore());
    }

    @Test
    void timelineEndpointAcceptsLimitAndCursor() throws Exception {
        Models.Item item = startItem("接口分页", "2026-12-14");
        record(item.id(), "2026-12-15", input -> input.summary = "补充");

        MvcResult first = mockMvc.perform(get("/api/items/" + item.id()).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.has_more").value(true))
                .andExpect(jsonPath("$.events.length()").value(1))
                .andReturn();
        var body = json.readTree(first.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        long cursor = body.get("events").get(0).get("id").asLong();

        mockMvc.perform(get("/api/items/" + item.id()).param("limit", "1").param("before_id", String.valueOf(cursor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.has_more").value(false))
                .andExpect(jsonPath("$.events.length()").value(1));
    }

    @Test
    void mergedAliasEventsStayInPagedTimeline() {
        Models.Item source = startItem("源事项", "2026-12-14");
        Models.Item target = startItem("目标事项", "2026-12-15");
        ledger.mergeItems(source.id(), target.id(), "2026-12-16", recorded());

        Models.TimelineView all = ledger.getTimelinePage(target.id(), 10, null);
        assertEquals(3, all.total());
        assertTrue(all.events().stream().anyMatch(Models.TimelineEvent::restoredFromMerge));

        Models.TimelineView page = ledger.getTimelinePage(target.id(), 1, null);
        assertEquals(1, page.events().size());
        assertTrue(page.hasMore());
    }
}
