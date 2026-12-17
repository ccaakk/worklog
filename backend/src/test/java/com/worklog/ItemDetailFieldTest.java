package com.worklog;

import com.worklog.config.DatabaseSchema;
import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ItemDetailFieldTest extends IntegrationTestBase {
    @Autowired
    private DatabaseSchema schema;

    private String json(Object value) throws Exception {
        return json.writeValueAsString(value);
    }

    @Test
    void proposalCreateWithDetailStoresItOnTheItemAndTimeline() throws Exception {
        Models.NoteView note = proposals.createNote(
                "要接一个新需求：给报表加导出，导出成 Excel，月底前给财务用", TODAY, null, recorded()
        );
        Models.RawChange change = new Models.RawChange("create", null, "2026-12-16", "报表导出",
                "报表", "in_progress", null, null, "新需求：报表导出", "给报表加导出", "背景：财务月底要用\n目标：报表导出成 Excel");
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), new Models.RawCapture("新需求：报表导出", List.of(change)),
                TODAY, "claude-code", recorded()
        );
        Models.ProposedChange proposed = proposal.changes().get(0);
        assertTrue(proposed.fields().contains("detail"));
        assertEquals("背景：财务月底要用\n目标：报表导出成 Excel", proposed.detail());

        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("id", proposed.id());
        selection.put("accept", true);
        Models.ProposalView confirmed = proposals.confirmProposal(
                proposal.id(), List.of(selection), TODAY, recorded(), "claude-code"
        );
        assertEquals("applied", confirmed.status());

        Models.Item item = ledger.listItems(false).get(0);
        assertEquals("背景：财务月底要用\n目标：报表导出成 Excel", item.detail());
        mockMvc.perform(get("/api/items/" + item.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.detail").value("背景：财务月底要用\n目标：报表导出成 Excel"));
    }

    @Test
    void proposalUpdateOfOnlyDetailRecordsAnEventAndSurvivesLaterUpdates() {
        Models.Item item = startItem("报表导出", "2026-12-15");
        assertNull(item.detail());
        Models.NoteView note = proposals.createNote(
                "对了报表导出那个需求，就是给财务月底出 Excel 用的", TODAY, null, recorded()
        );
        Models.RawChange update = new Models.RawChange("update", item.id(), "2026-12-16", null, null,
                null, null, null, "补充需求说明", "给财务月底出 Excel 用的", "背景：财务月底要出 Excel");
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), new Models.RawCapture("补充报表导出需求说明", List.of(update)),
                TODAY, "claude-code", recorded()
        );
        Models.ProposedChange change = proposal.changes().get(0);
        assertEquals(List.of("detail", "summary"), change.fields());

        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("id", change.id());
        selection.put("accept", true);
        proposals.confirmProposal(proposal.id(), List.of(selection), TODAY, recorded(), "claude-code");

        Models.Item updated = ledger.resolveItem(item.id());
        assertEquals("背景：财务月底要出 Excel", updated.detail());
        Models.TimelineEvent event = ledger.getTimeline(item.id()).events().get(0);
        assertEquals("背景：财务月底要出 Excel", event.patch().get("detail"));
        assertTrue(event.before().containsKey("detail"));
        assertNull(event.before().get("detail"));

        record(item.id(), "2026-12-17", input -> input.status("blocked"));
        Models.Item afterStatusChange = ledger.resolveItem(item.id());
        assertEquals("blocked", afterStatusChange.status());
        assertEquals("背景：财务月底要出 Excel", afterStatusChange.detail());
    }

    @Test
    void proposalUpdateOnlyDetailIsKeptWithoutSummary() {
        Models.Item item = startItem("报表导出", "2026-12-15");
        Models.NoteView note = proposals.createNote("报表导出要导出 Excel", TODAY, null, recorded());
        Models.RawChange update = new Models.RawChange("update", item.id(), "2026-12-16", null, null,
                null, null, null, "", "报表导出要导出 Excel", "需求：导出 Excel");
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), new Models.RawCapture("补充说明", List.of(update)),
                TODAY, "claude-code", recorded()
        );
        assertEquals(1, proposal.changes().size());
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("id", proposal.changes().get(0).id());
        selection.put("accept", true);
        proposals.confirmProposal(proposal.id(), List.of(selection), TODAY, recorded(), "claude-code");
        assertEquals("需求：导出 Excel", ledger.resolveItem(item.id()).detail());
    }

    @Test
    void confirmationCanOverrideDetailAndRejectOverlongDetail() {
        Models.Item item = startItem("报表导出", "2026-12-15");
        Models.NoteView note = proposals.createNote("报表导出要导出 Excel", TODAY, null, recorded());
        Models.RawChange update = new Models.RawChange("update", item.id(), "2026-12-16", null, null,
                null, null, null, "补充说明", "报表导出要导出 Excel", "需求：导出 Excel");
        Models.ProposalView proposal = proposals.submitProposal(
                note.id(), new Models.RawCapture("补充说明", List.of(update)),
                TODAY, "claude-code", recorded()
        );
        Models.ProposedChange change = proposal.changes().get(0);

        Map<String, Object> tooLong = new LinkedHashMap<>();
        tooLong.put("id", change.id());
        tooLong.put("accept", true);
        tooLong.put("detail", "长".repeat(2001));
        org.junit.jupiter.api.Assertions.assertThrows(com.worklog.domain.DomainException.class, () ->
                proposals.confirmProposal(proposal.id(), List.of(tooLong), TODAY, recorded(), "claude-code"));
        assertNull(ledger.resolveItem(item.id()).detail());

        Map<String, Object> override = new LinkedHashMap<>();
        override.put("id", change.id());
        override.put("accept", true);
        override.put("detail", "确认时改写的需求说明");
        proposals.confirmProposal(proposal.id(), List.of(override), TODAY, recorded(), "claude-code");
        assertEquals("确认时改写的需求说明", ledger.resolveItem(item.id()).detail());
    }

    @Test
    void webCreatePatchAndClearDetailWithLengthValidation() throws Exception {
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("title", "报表导出");
        create.put("category", "报表");
        create.put("status", "planned");
        create.put("detail", "  背景：财务月底要报表\n目标：导出 Excel  ");
        String created = mockMvc.perform(post("/api/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.item.detail").value("背景：财务月底要报表\n目标：导出 Excel"))
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(created).path("item").path("id").asText();

        Map<String, Object> patchBody = new LinkedHashMap<>();
        patchBody.put("detail", "改后的需求说明");
        mockMvc.perform(patch("/api/items/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(patchBody)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.detail").value("改后的需求说明"))
                .andExpect(jsonPath("$.events[0].patch.detail").value("改后的需求说明"));
        assertEquals("改后的需求说明", ledger.resolveItem(id).detail());

        Map<String, Object> clear = new LinkedHashMap<>();
        clear.put("detail", null);
        mockMvc.perform(patch("/api/items/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(clear)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.detail").value(org.hamcrest.Matchers.nullValue()));
        assertNull(ledger.resolveItem(id).detail());

        Map<String, Object> tooLong = new LinkedHashMap<>();
        tooLong.put("detail", "长".repeat(2001));
        mockMvc.perform(patch("/api/items/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(tooLong)))
                .andExpect(status().isBadRequest());

        Map<String, Object> createTooLong = new LinkedHashMap<>();
        createTooLong.put("title", "超长说明");
        createTooLong.put("detail", "长".repeat(2001));
        mockMvc.perform(post("/api/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(createTooLong)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void legacyItemsTableWithoutDetailColumnGetsItAddedAsNull() {
        Models.Item before = startItem("老事项", "2026-12-15");
        jdbc.execute("ALTER TABLE items DROP COLUMN detail");
        List<String> columns = jdbc.query("PRAGMA table_info(items)", (rs, rowNum) -> rs.getString("name"));
        assertFalse(columns.contains("detail"));

        schema.ensureSchema();

        List<String> migrated = jdbc.query("PRAGMA table_info(items)", (rs, rowNum) -> rs.getString("name"));
        assertTrue(migrated.contains("detail"));
        Models.Item after = ledger.resolveItem(before.id());
        assertNull(after.detail());
        assertEquals("老事项", after.title());
    }
}
