package com.worklog;

import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InboxIgnoreTest extends IntegrationTestBase {
    private String bearer() {
        return "Bearer " + tokens.token();
    }

    @Test
    void ignoredNoteLeavesInboxAndCountsButStaysVisibleInRecentNotes() throws Exception {
        Models.NoteView note = proposals.createNote("中午吃啥呢 asdf", TODAY, null, recorded());
        assertEquals(1, proposals.countPendingNotes());
        assertEquals(1, proposals.listInbox(30).size());

        mockMvc.perform(post("/api/notes/" + note.id() + "/ignore"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.note.ignored_at").exists());

        assertEquals(0, proposals.countPendingNotes());
        assertEquals(0, proposals.listInbox(30).size());
        assertEquals(1, proposals.listNotes(30).size());
        assertNotNull(proposals.listNotes(30).get(0).ignoredAt());
        mockMvc.perform(get("/api/status"))
                .andExpect(jsonPath("$.pending_notes").value(0));
        mockMvc.perform(get("/api/agent/inbox").header("Authorization", bearer()))
                .andExpect(jsonPath("$.notes.length()").value(0));

        mockMvc.perform(post("/api/agent/notes/" + note.id() + "/unignore"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/notes/" + note.id() + "/unignore"))
                .andExpect(status().isOk());
        assertNull(proposals.getNote(note.id()).ignoredAt());
        assertEquals(1, proposals.countPendingNotes());
        assertEquals(1, proposals.listInbox(30).size());
    }

    @Test
    void noteWithPendingOrAppliedProposalCannotBeIgnoredButDiscardedCan() throws Exception {
        Models.NoteView note = proposals.createNote("登录接口联调推进到六成", TODAY, null, recorded());
        Models.RawChange change = new Models.RawChange("create", null, "2026-12-16", "登录接口联调", "登录改版",
                "in_progress", 60, "stated", "推进到六成", "登录接口联调推进到六成", null);
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), new Models.RawCapture("推进联调", List.of(change)), TODAY, "claude-code", recorded()
        );

        mockMvc.perform(post("/api/notes/" + note.id() + "/ignore"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/agent/notes/" + note.id() + "/ignore").header("Authorization", bearer()))
                .andExpect(status().isConflict());

        proposals.discardProposal(proposal.id());
        mockMvc.perform(post("/api/notes/" + note.id() + "/ignore"))
                .andExpect(status().isOk());
        assertEquals(0, proposals.listInbox(30).size());
        mockMvc.perform(post("/api/notes/" + note.id() + "/unignore"))
                .andExpect(status().isOk());

        Models.ProposalView resubmitted = proposals.submitProposal(
                note.id(), new Models.RawCapture("推进联调", List.of(change)), TODAY, "claude-code", recorded()
        );
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("id", resubmitted.changes().get(0).id());
        selection.put("accept", true);
        assertEquals("applied", proposals.confirmProposal(
                resubmitted.id(), List.of(selection), TODAY, recorded(), "web"
        ).status());

        mockMvc.perform(post("/api/notes/" + note.id() + "/ignore"))
                .andExpect(status().isConflict());
        assertEquals(1, ledger.listItems(false).size());
    }

    @Test
    void ignoringUnknownNoteIsNotFound() throws Exception {
        mockMvc.perform(post("/api/notes/no-such-note/ignore"))
                .andExpect(status().isNotFound());
    }
}
