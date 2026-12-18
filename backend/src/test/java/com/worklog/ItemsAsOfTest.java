package com.worklog;

import com.worklog.domain.LedgerService;
import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ItemsAsOfTest extends IntegrationTestBase {
    private String bearer() {
        return "Bearer " + tokens.token();
    }

    @Test
    void endpointRequiresTokenValidatesDateAndSerializesSnapshot() throws Exception {
        startItem("登录接口联调", "2026-12-01", "in_progress", 50);

        mockMvc.perform(get("/api/agent/items"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/agent/items").param("as_of", "2026-13-01")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("日期格式应为 YYYY-MM-DD"));
        mockMvc.perform(get("/api/agent/items").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.as_of").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.today").value(time.today()))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].title").value("登录接口联调"))
                .andExpect(jsonPath("$.items[0].category").value("测试项目"))
                .andExpect(jsonPath("$.items[0].status").value("in_progress"))
                .andExpect(jsonPath("$.items[0].progress").value(50))
                .andExpect(jsonPath("$.items[0].progress_basis").value("stated"));
        mockMvc.perform(get("/api/agent/items").param("as_of", "2026-12-21")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.as_of").value("2026-12-21"))
                .andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    void snapshotReflectsStateAsOfExclusiveDate() {
        Models.Item developing = startItem("登录接口联调", "2026-12-01", "in_progress", 50);
        record(developing.id(), "2026-12-16",
                input -> input.progress(80).progressBasis("confirmed_estimate"));
        Models.Item planned = startItem("待排期的事", "2026-12-10", "planned", null);
        Models.Item fresh = startItem("今天才开始的事", TODAY, "in_progress", 30);

        Models.ItemsAsOf early = ledger.listItemsAsOf("2026-12-10");
        assertEquals("2026-12-10", early.asOf());
        assertEquals(time.today(), early.today());
        assertEquals(1, early.items().size());
        Models.ItemSnapshot snapshot = early.items().get(0);
        assertEquals(developing.id(), snapshot.itemId());
        assertEquals("登录接口联调", snapshot.title());
        assertEquals("测试项目", snapshot.category());
        assertEquals("in_progress", snapshot.status());
        assertEquals(50, snapshot.progress().intValue());
        assertEquals("stated", snapshot.progressBasis());

        // A record dated exactly on as_of is excluded (same exclusive boundary as period.end).
        Models.ItemsAsOf beforeUpdate = ledger.listItemsAsOf("2026-12-16");
        assertEquals(2, beforeUpdate.items().size());
        assertEquals(50, find(beforeUpdate, developing.id()).progress().intValue());
        assertEquals("planned", find(beforeUpdate, planned.id()).status());
        assertNull(find(beforeUpdate, planned.id()).progress());
        assertTrue(beforeUpdate.items().stream().noneMatch(item -> item.itemId().equals(fresh.id())));

        Models.ItemsAsOf current = ledger.listItemsAsOf(null);
        assertNull(current.asOf());
        assertEquals(3, current.items().size());
        Models.ItemSnapshot updated = find(current, developing.id());
        assertEquals(80, updated.progress().intValue());
        assertEquals("confirmed_estimate", updated.progressBasis());
        assertEquals(30, find(current, fresh.id()).progress().intValue());
    }

    @Test
    void mergedSourcesAreHiddenAndUncategorizedItemsSortLast() {
        Models.Item target = startItem("故障画像需求", "2026-12-01", "in_progress", 40);
        Models.Item source = startItem("故障画像旧条目", "2026-12-02", "in_progress", 40);
        ledger.mergeItems(source.id(), target.id(), TODAY, recorded());
        LedgerService.CreateItemInput input = new LedgerService.CreateItemInput();
        input.title = "还没有分类的事";
        input.status = "in_progress";
        input.occurredOn = "2026-12-05";
        input.summary = "开始 还没有分类的事";
        Models.Item uncategorized = ledger.createItem(input, recorded());

        Models.ItemsAsOf snapshot = ledger.listItemsAsOf("2026-12-21");
        assertEquals("2026-12-21", snapshot.asOf());
        assertEquals(2, snapshot.items().size());
        assertEquals(target.id(), snapshot.items().get(0).itemId());
        assertEquals(uncategorized.id(), snapshot.items().get(1).itemId());
        assertNull(snapshot.items().get(1).category());
        assertTrue(snapshot.items().stream().noneMatch(item -> item.itemId().equals(source.id())));
    }

    @Test
    void snapshotIncludesFirstSeenAndDoneDates() {
        Models.Item developing = startItem("持续开发", "2026-12-01", "in_progress", 50);
        record(developing.id(), "2026-12-16", input -> input.progress(80));
        Models.Item finished = startItem("已完成的事", "2026-12-02", "in_progress", 30);
        record(finished.id(), "2026-12-15", input -> {
            input.status("done");
            input.summary = "做完了";
        });
        Models.Item reopened = startItem("完成又重开", "2026-12-03", "in_progress", 30);
        record(reopened.id(), "2026-12-15", input -> input.status("done"));
        record(reopened.id(), "2026-12-16", input -> input.status("in_progress"));

        Models.ItemsAsOf beforeDone = ledger.listItemsAsOf("2026-12-15");
        Models.ItemSnapshot finishedBefore = find(beforeDone, finished.id());
        assertEquals("in_progress", finishedBefore.status());
        assertNull(finishedBefore.doneOn());
        assertEquals("2026-12-02", finishedBefore.firstSeenOn());
        assertNull(find(beforeDone, reopened.id()).doneOn());

        Models.ItemsAsOf atEnd = ledger.listItemsAsOf("2026-12-17");
        Models.ItemSnapshot done = find(atEnd, finished.id());
        assertEquals("2026-12-15", done.doneOn());
        assertEquals("2026-12-02", done.firstSeenOn());
        assertNull(find(atEnd, reopened.id()).doneOn());
        Models.ItemSnapshot stillDeveloping = find(atEnd, developing.id());
        assertEquals("2026-12-01", stillDeveloping.firstSeenOn());
        assertNull(stillDeveloping.doneOn());

        Models.ItemsAsOf current = ledger.listItemsAsOf(null);
        assertEquals("2026-12-15", find(current, finished.id()).doneOn());
        assertEquals("2026-12-01", find(current, developing.id()).firstSeenOn());
    }

    private static Models.ItemSnapshot find(Models.ItemsAsOf snapshot, String itemId) {
        return snapshot.items().stream()
                .filter(item -> item.itemId().equals(itemId))
                .findFirst()
                .orElseThrow();
    }
}
