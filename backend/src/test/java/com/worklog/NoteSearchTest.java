package com.worklog;

import com.worklog.domain.DomainException;
import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NoteSearchTest extends IntegrationTestBase {
    private String bearer() {
        return "Bearer " + tokens.token();
    }

    @Test
    void chinesePhraseMatchesThroughFtsWithSnippet() {
        Models.NoteView note = proposals.createNote(
                "今天把支付回调的签名校验补完了，还剩退款通知要接", TODAY, null, recorded()
        );
        Models.NoteSearchResult result = proposals.searchNotes("支付回调", 20);
        assertEquals(1, result.notes().size());
        Models.NoteHit hit = result.notes().get(0);
        assertEquals(note.id(), hit.id());
        assertEquals(TODAY, hit.capturedOn());
        assertTrue(hit.snippet().contains("支付回调"));
        assertTrue(hit.snippet().length() < note.rawText().length() + 2);
    }

    @Test
    void twoCharacterChineseQueryFallsBackToLike() {
        proposals.createNote("今天把支付回调的签名校验补完了", TODAY, null, recorded());
        proposals.createNote("无关的一条记录", TODAY, null, recorded());
        Models.NoteSearchResult result = proposals.searchNotes("支付", 20);
        assertEquals(1, result.notes().size());
        assertTrue(result.notes().get(0).snippet().contains("支付"));
    }

    @Test
    void shortQueryTreatsWildcardsLiterally() {
        proposals.createNote("完成率 100% 的报表", TODAY, null, recorded());
        proposals.createNote("普通记录没有符号", TODAY, null, recorded());
        assertEquals(1, proposals.searchNotes("%", 20).notes().size());
        assertEquals(0, proposals.searchNotes("_", 20).notes().size());
    }

    @Test
    void rejectsBlankQuery() {
        assertThrows(DomainException.class, () -> proposals.searchNotes("   ", 20));
    }

    @Test
    void endpointsRequireTokenAndRespectLimit() throws Exception {
        proposals.createNote("支付回调签名校验一", TODAY, null, recorded());
        proposals.createNote("支付回调签名校验二", TODAY, null, recorded());
        proposals.createNote("支付回调签名校验三", TODAY, null, recorded());

        mockMvc.perform(get("/api/agent/notes/search").param("q", "支付回调"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/agent/notes/search")
                        .param("q", "支付回调").param("limit", "2")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.query").value("支付回调"))
                .andExpect(jsonPath("$.notes.length()").value(2));
        mockMvc.perform(get("/api/notes/search").param("q", "支付回调"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notes.length()").value(3));
        mockMvc.perform(get("/api/notes/search").param("q", ""))
                .andExpect(status().isBadRequest());
    }
}
