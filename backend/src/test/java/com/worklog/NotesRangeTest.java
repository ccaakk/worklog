package com.worklog;

import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NotesRangeTest extends IntegrationTestBase {
    private String bearer() {
        return "Bearer " + tokens.token();
    }

    @Test
    void listsNotesChronologicallyWithinHalfOpenRange() {
        Models.NoteView later = proposals.createNote("十二月十五日晚些", "2026-12-15", null, "2026-12-15T10:00:00.000Z");
        Models.NoteView earlier = proposals.createNote("十二月十五日早先", "2026-12-15", null, "2026-12-15T09:00:00.000Z");
        Models.NoteView nextDay = proposals.createNote("十二月十六日", "2026-12-16", null, "2026-12-16T09:00:00.000Z");
        proposals.createNote("范围外", "2026-12-17", null, "2026-12-17T09:00:00.000Z");

        Models.NoteRangeResult result = proposals.listNotesInRange("2026-12-15", "2026-12-17", 100, null, false);
        assertEquals("2026-12-15", result.start());
        assertEquals("2026-12-17", result.end());
        assertEquals(List.of(earlier.id(), later.id(), nextDay.id()),
                result.notes().stream().map(Models.NoteView::id).toList());
        assertFalse(result.hasMore());
        assertNull(result.nextAfterId());

        Models.NoteRangeResult secondDay = proposals.listNotesInRange("2026-12-16", "2026-12-17", 100, null, false);
        assertEquals(List.of(nextDay.id()),
                secondDay.notes().stream().map(Models.NoteView::id).toList());
    }

    @Test
    void pagesWithCursorAndFiltersIgnoredByDefault() {
        Models.NoteView first = proposals.createNote("第一条", "2026-12-15", null, "2026-12-15T09:00:00.000Z");
        Models.NoteView ignored = proposals.createNote("被忽略的一条", "2026-12-15", null, "2026-12-15T09:30:00.000Z");
        Models.NoteView third = proposals.createNote("第三条", "2026-12-15", null, "2026-12-15T10:00:00.000Z");
        proposals.ignoreNote(ignored.id());

        Models.NoteRangeResult page1 = proposals.listNotesInRange("2026-12-15", "2026-12-16", 1, null, false);
        assertEquals(List.of(first.id()), page1.notes().stream().map(Models.NoteView::id).toList());
        assertTrue(page1.hasMore());
        assertEquals(first.id(), page1.nextAfterId());

        Models.NoteRangeResult page2 = proposals.listNotesInRange("2026-12-15", "2026-12-16", 1, page1.nextAfterId(), false);
        assertEquals(List.of(third.id()), page2.notes().stream().map(Models.NoteView::id).toList());
        assertFalse(page2.hasMore());
        assertNull(page2.nextAfterId());

        Models.NoteRangeResult withIgnored = proposals.listNotesInRange("2026-12-15", "2026-12-16", 100, null, true);
        assertEquals(3, withIgnored.notes().size());
        Models.NoteView ignoredView = withIgnored.notes().stream()
                .filter(note -> note.id().equals(ignored.id())).findFirst().orElseThrow();
        assertNotNull(ignoredView.ignoredAt());
    }

    @Test
    void endpointValidatesRangeCursorAndSerializesNotes() throws Exception {
        Models.NoteView first = proposals.createNote("接口里的一条", "2026-12-15", null, "2026-12-15T09:00:00.000Z");
        proposals.createNote("接口里的第二条", "2026-12-16", null, "2026-12-16T09:00:00.000Z");

        mockMvc.perform(get("/api/agent/notes")
                        .param("start", "2026-12-15").param("end", "2026-12-17"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/agent/notes").param("start", "2026-12-15")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("需要同时提供 start 和 end（YYYY-MM-DD）"));
        mockMvc.perform(get("/api/agent/notes").param("start", "2026-13-01").param("end", "2026-12-17")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("日期格式应为 YYYY-MM-DD"));
        mockMvc.perform(get("/api/agent/notes").param("start", "2026-12-17").param("end", "2026-12-17")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("日期范围无效：开始日期必须早于结束日期"));
        mockMvc.perform(get("/api/agent/notes").param("start", "2026-10-01").param("end", "2026-12-17")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("日期范围不能超过 62 天"));
        mockMvc.perform(get("/api/agent/notes").param("start", "2026-12-15").param("end", "2026-12-17")
                        .param("after_id", "missing").header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("分页游标无效"));

        mockMvc.perform(get("/api/agent/notes")
                        .param("start", "2026-12-15").param("end", "2026-12-17")
                        .param("limit", "1")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.start").value("2026-12-15"))
                .andExpect(jsonPath("$.end").value("2026-12-17"))
                .andExpect(jsonPath("$.has_more").value(true))
                .andExpect(jsonPath("$.next_after_id").value(first.id()))
                .andExpect(jsonPath("$.notes.length()").value(1))
                .andExpect(jsonPath("$.notes[0].id").value(first.id()))
                .andExpect(jsonPath("$.notes[0].raw_text").value("接口里的一条"))
                .andExpect(jsonPath("$.notes[0].captured_on").value("2026-12-15"));

        mockMvc.perform(get("/api/agent/notes")
                        .param("start", "2026-12-15").param("end", "2026-12-17")
                        .param("limit", "1").param("after_id", first.id())
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notes.length()").value(1))
                .andExpect(jsonPath("$.notes[0].raw_text").value("接口里的第二条"))
                .andExpect(jsonPath("$.has_more").value(false))
                .andExpect(jsonPath("$.next_after_id").value(org.hamcrest.Matchers.nullValue()));
    }
}
