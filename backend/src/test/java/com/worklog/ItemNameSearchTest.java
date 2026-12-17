package com.worklog;

import com.worklog.domain.LedgerService;
import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemNameSearchTest extends IntegrationTestBase {
    private Models.Candidate byId(Models.SearchResult result, String id) {
        return result.candidates().stream().filter(c -> c.id().equals(id)).findFirst().orElse(null);
    }

    @Test
    void newItemIsSearchableByExactTitle() {
        Models.Item item = startItem("登录联调", "2026-12-16");
        Models.SearchResult result = validator.search("登录联调", 12);
        assertEquals("unique_strong", result.verdict());
        assertEquals(item.id(), result.suggestedItemId());
        Models.Candidate first = result.candidates().get(0);
        assertEquals(item.id(), first.id());
        assertEquals("title_exact", first.match().tier());
        assertEquals("strong", first.match().strength());
        assertEquals("title", first.match().matchedKind());
        assertEquals("登录联调", first.match().matchedName());
    }

    @Test
    void renameKeepsOldTitleSearchableAsAlias() {
        Models.Item item = startItem("登录联调", "2026-12-16");
        record(item.id(), "2026-12-17", input -> input.title("登录接口联调"));

        Models.SearchResult byOld = validator.search("登录联调任务", 12);
        assertEquals("unique_strong", byOld.verdict());
        assertEquals(item.id(), byOld.suggestedItemId());
        Models.Candidate old = byId(byOld, item.id());
        assertEquals("alias_exact", old.match().tier());
        assertEquals("alias", old.match().matchedKind());
        assertEquals("登录联调", old.match().matchedName());

        Models.SearchResult byNew = validator.search("登录接口联调", 12);
        assertEquals("unique_strong", byNew.verdict());
        assertEquals("title_exact", byId(byNew, item.id()).match().tier());
    }

    @Test
    void mergedSourceTitleResolvesToSurvivorAndChains() {
        Models.Item first = startItem("登录联调", "2026-12-14");
        Models.Item second = startItem("登录接口联调", "2026-12-15");
        Models.Item third = startItem("登录联调二期", "2026-12-16");
        ledger.mergeItems(first.id(), second.id(), "2026-12-17", recorded());
        ledger.mergeItems(second.id(), third.id(), "2026-12-17", recorded());

        Models.SearchResult oldest = validator.search("登录联调", 12);
        assertEquals("unique_strong", oldest.verdict());
        assertEquals(third.id(), oldest.suggestedItemId());
        assertEquals("alias_exact", byId(oldest, third.id()).match().tier());

        Models.SearchResult middle = validator.search("登录接口联调", 12);
        assertEquals("unique_strong", middle.verdict());
        assertEquals(third.id(), middle.suggestedItemId());
        assertEquals("alias_exact", byId(middle, third.id()).match().tier());
    }

    @Test
    void twoActiveItemsWithSameNameAreMultipleStrong() {
        Models.Item one = startItem("登录联调", "2026-12-14");
        Models.Item two = startItem("登录联调", "2026-12-15");
        Models.SearchResult result = validator.search("登录联调", 12);
        assertEquals("multiple_strong", result.verdict());
        assertNull(result.suggestedItemId());
        long strong = result.candidates().stream().filter(c -> c.match().strength().equals("strong")).count();
        assertEquals(2, strong);
        assertTrue(byId(result, one.id()) != null && byId(result, two.id()) != null);
    }

    @Test
    void aliasCollisionWithAnotherItemIsMultipleStrong() {
        Models.Item renamed = startItem("登录联调", "2026-12-14");
        record(renamed.id(), "2026-12-15", input -> input.title("登录接口联调"));
        Models.Item fresh = startItem("登录联调", "2026-12-16");
        Models.SearchResult result = validator.search("登录联调", 12);
        assertEquals("multiple_strong", result.verdict());
        assertNull(result.suggestedItemId());
        assertEquals("alias_exact", byId(result, renamed.id()).match().tier());
        assertEquals("title_exact", byId(result, fresh.id()).match().tier());
    }

    @Test
    void severalNamesOfOneItemCountOnce() {
        Models.Item item = startItem("登录联调", "2026-12-14");
        record(item.id(), "2026-12-15", input -> input.title("登录接口联调"));

        Models.SearchResult exact = validator.search("登录联调", 12);
        assertEquals("unique_strong", exact.verdict());
        assertEquals(1, exact.candidates().stream().filter(c -> c.id().equals(item.id())).count());

        Models.SearchResult partial = validator.search("登录", 12);
        assertEquals("fuzzy_only", partial.verdict());
        assertNull(partial.suggestedItemId());
        assertEquals("title_contains", byId(partial, item.id()).match().tier());
    }

    @Test
    void keywordMatchIsFuzzyAndThresholded() {
        Models.Item item = startItem("登录接口联调", "2026-12-16");
        Models.SearchResult keyword = validator.search("联调接口", 12);
        assertEquals("fuzzy_only", keyword.verdict());
        assertEquals("keyword", byId(keyword, item.id()).match().tier());
        assertEquals("medium", byId(keyword, item.id()).match().strength());

        Models.SearchResult weak = validator.search("退款接口", 12);
        assertEquals("none", weak.verdict());
        assertEquals("recent", byId(weak, item.id()).match().tier());
    }

    @Test
    void noLiteralMatchYieldsNoneWithRecentOnly() {
        Models.Item item = startItem("登录接口联调", "2026-12-16");
        Models.SearchResult unrelated = validator.search("完全无关的词汇", 12);
        assertEquals("none", unrelated.verdict());
        assertNull(unrelated.suggestedItemId());
        Models.Candidate candidate = byId(unrelated, item.id());
        assertEquals("recent", candidate.match().tier());
        assertEquals("weak", candidate.match().strength());
        assertNull(candidate.match().matchedName());

        Models.SearchResult empty = validator.search("", 12);
        assertEquals("none", empty.verdict());
        assertEquals("", empty.normalizedQuery());
        assertEquals("recent", byId(empty, item.id()).match().tier());
    }

    @Test
    void droppedItemsAreSearchableAndDoneItemsStaySearchable() {
        Models.Item dropped = startItem("废弃事项", "2026-12-14", "dropped");
        Models.Item done = startItem("已完成事项", "2026-12-15", "done");
        Models.SearchResult result = validator.search("废弃事项", 12);
        assertEquals("unique_strong", result.verdict());
        assertEquals(dropped.id(), result.suggestedItemId());
        Models.Candidate droppedCandidate = byId(result, dropped.id());
        assertEquals("dropped", droppedCandidate.status());
        assertEquals("title_exact", droppedCandidate.match().tier());
        Models.SearchResult doneResult = validator.search("已完成事项", 12);
        assertEquals("unique_strong", doneResult.verdict());
        assertEquals(done.id(), doneResult.suggestedItemId());
    }

    @Test
    void droppedCandidateRanksAfterActiveOnSameTier() {
        Models.Item active = startItem("登录接口联调", "2026-12-15");
        Models.Item dropped = startItem("登录联调二期", "2026-12-16", "dropped");
        Models.SearchResult result = validator.search("登录", 12);
        assertEquals("fuzzy_only", result.verdict());
        assertEquals("title_contains", byId(result, active.id()).match().tier());
        assertEquals("title_contains", byId(result, dropped.id()).match().tier());
        List<String> order = result.candidates().stream().map(Models.Candidate::id).toList();
        assertTrue(order.indexOf(active.id()) < order.indexOf(dropped.id()));
    }

    @Test
    void backfillRecoversLegacyTitlesAndIsIdempotent() {
        Models.Item item = startItem("登录联调", "2026-12-14");
        record(item.id(), "2026-12-15", input -> input.title("登录接口联调"));
        jdbc.update("DELETE FROM item_names");
        assertEquals("keyword", byId(validator.search("登录联调", 12), item.id()).match().tier());

        ledger.backfillItemNames();
        Models.SearchResult after = validator.search("登录联调", 12);
        assertEquals("unique_strong", after.verdict());
        assertEquals("alias_exact", byId(after, item.id()).match().tier());
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM item_names", Integer.class) >= 2);

        List<LedgerService.ItemNameRow> names = ledger.listItemNames();
        ledger.backfillItemNames();
        assertEquals(names.size(), ledger.listItemNames().size());
        assertFalse(names.isEmpty());
    }
}
