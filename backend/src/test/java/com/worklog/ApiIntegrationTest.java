package com.worklog;

import com.worklog.domain.Models;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiIntegrationTest extends IntegrationTestBase {
    private String bearer() {
        return "Bearer " + tokens.token();
    }

    private String json(Object value) throws Exception {
        return json.writeValueAsString(value);
    }

    private Map<String, Object> createProposalBody() {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("kind", "create");
        change.put("target_item_id", null);
        change.put("occurred_on", "2026-12-17");
        change.put("title", "登录接口联调");
        change.put("category", "登录改版");
        change.put("status", "in_progress");
        change.put("progress", 70);
        change.put("progress_basis", "stated");
        change.put("summary", "登录接口联调完成七成");
        change.put("evidence", "登录接口联调完了七成");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("summary", "登录接口联调推进到七成");
        body.put("changes", List.of(change));
        return body;
    }

    private MvcResult createAgentNote(String text, String requestId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", text);
        body.put("client_request_id", requestId);
        return mockMvc.perform(post("/api/agent/notes")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(body)))
                .andExpect(status().isCreated())
                .andReturn();
    }

    private Map<String, Object> selectionFor(Object proposalJson, boolean accept) {
        Map<?, ?> proposal = (Map<?, ?>) proposalJson;
        List<?> changes = (List<?>) proposal.get("changes");
        Map<String, Object> change = (Map<String, Object>) changes.get(0);
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("id", change.get("id"));
        selection.put("accept", accept);
        return selection;
    }

    @Test
    void agentEndpointsRequireTheLocalToken() throws Exception {
        mockMvc.perform(get("/api/agent/inbox"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").exists());
        mockMvc.perform(get("/api/agent/inbox").header("Authorization", "Bearer wrong-token"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/agent/inbox").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notes").isArray());
        mockMvc.perform(get("/api/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app").value("worklog-agent"))
                .andExpect(jsonPath("$.pending_notes").value(0));
    }

    @Test
    void nonLoopbackHostHeadersAreRejected() throws Exception {
        mockMvc.perform(get("/api/status").header("Host", "evil.example"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").exists());
        mockMvc.perform(get("/api/status").header("Host", "127.0.0.1:8787"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/status").header("Host", "localhost:5173"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/status").header("Host", "[::1]:8787"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/agent/inbox").header("Host", "evil.example").header("Authorization", bearer()))
                .andExpect(status().isForbidden());
    }

    @Test
    void browserNoteIsOnlySavedAndWaitsInInboxWithoutCreatingItems() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("text", "今天把登录接口联调完了七成");
        mockMvc.perform(post("/api/notes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.note.proposal").doesNotExist());
        assertEquals(0, ledger.listItems(false).size());
        assertEquals(0, proposals.countPendingProposals());
        assertEquals(1, proposals.countPendingNotes());
        mockMvc.perform(get("/api/status"))
                .andExpect(jsonPath("$.pending_notes").value(1));
        mockMvc.perform(get("/api/agent/inbox").header("Authorization", bearer()))
                .andExpect(jsonPath("$.notes.length()").value(1));
    }

    @Test
    void proposalDoesNotWriteUntilConfirmedThenRecordsBothChannels() throws Exception {
        MvcResult noteResult = createAgentNote("今天把登录接口联调完了七成", "req-1");
        String noteId = com.jayway.jsonpath.JsonPath.read(noteResult.getResponse().getContentAsString(), "$.note.id");

        MvcResult proposalResult = mockMvc.perform(post("/api/agent/notes/" + noteId + "/proposals")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(createProposalBody())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposal.status").value("pending"))
                .andExpect(jsonPath("$.proposal.proposed_by").value("claude-code"))
                .andExpect(jsonPath("$.proposal.changes[0].progress").value(70))
                .andReturn();
        String proposalId = com.jayway.jsonpath.JsonPath.read(proposalResult.getResponse().getContentAsString(), "$.proposal.id");
        Object proposalJson = com.jayway.jsonpath.JsonPath.read(proposalResult.getResponse().getContentAsString(), "$.proposal");

        mockMvc.perform(get("/api/items"))
                .andExpect(jsonPath("$.items.length()").value(0));

        Map<String, Object> confirm = new LinkedHashMap<>();
        confirm.put("changes", List.of(selectionFor(proposalJson, true)));
        mockMvc.perform(post("/api/agent/proposals/" + proposalId + "/confirm")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(confirm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposal.status").value("applied"))
                .andExpect(jsonPath("$.proposal.confirmed_via").value("claude-code"));

        mockMvc.perform(get("/api/items"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].title").value("登录接口联调"))
                .andExpect(jsonPath("$.items[0].progress_basis").value("stated"));
        assertEquals("claude-code", jdbc.queryForObject("SELECT confirmed_via FROM proposals WHERE id = ?", String.class, proposalId));
        assertEquals("agent", jdbc.queryForObject("SELECT actor FROM item_events LIMIT 1", String.class));

        mockMvc.perform(post("/api/agent/proposals/" + proposalId + "/confirm")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(confirm)))
                .andExpect(status().isConflict());
        assertEquals(1, ledger.listItems(false).size());
    }

    @Test
    void agentCannotDirectlyMutateItems() throws Exception {
        Models.Item item = startItem("已有事项", "2026-12-15");
        Map<String, Object> patch = new HashMap<>();
        patch.put("title", "被代理改名");
        mockMvc.perform(patch("/api/agent/items/" + item.id())
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(patch)))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(post("/api/agent/items")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(patch)))
                .andExpect(status().isMethodNotAllowed());
        assertEquals("已有事项", ledger.resolveItem(item.id()).title());
    }

    @Test
    void browserConfirmationIsRecordedAsWebChannel() throws Exception {
        Map<String, Object> noteBody = new HashMap<>();
        noteBody.put("text", "今天把登录接口联调完了七成");
        MvcResult noteResult = mockMvc.perform(post("/api/notes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(noteBody)))
                .andExpect(status().isCreated()).andReturn();
        String noteId = com.jayway.jsonpath.JsonPath.read(noteResult.getResponse().getContentAsString(), "$.note.id");
        MvcResult proposalResult = mockMvc.perform(post("/api/agent/notes/" + noteId + "/proposals")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(createProposalBody())))
                .andExpect(status().isOk()).andReturn();
        String proposalId = com.jayway.jsonpath.JsonPath.read(proposalResult.getResponse().getContentAsString(), "$.proposal.id");
        Object proposalJson = com.jayway.jsonpath.JsonPath.read(proposalResult.getResponse().getContentAsString(), "$.proposal");
        Map<String, Object> confirm = new LinkedHashMap<>();
        confirm.put("changes", List.of(selectionFor(proposalJson, true)));
        mockMvc.perform(post("/api/proposals/" + proposalId + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(confirm)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposal.status").value("applied"))
                .andExpect(jsonPath("$.proposal.confirmed_via").value("web"));
        mockMvc.perform(post("/api/agent/notes/" + noteId + "/proposals")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(createProposalBody())))
                .andExpect(status().isConflict());
    }

    @Test
    void manualItemAndReportEndpointsKeepTheirContract() throws Exception {
        Map<String, Object> itemBody = new LinkedHashMap<>();
        itemBody.put("title", "手动记录的事项");
        itemBody.put("category", "测试");
        itemBody.put("status", "in_progress");
        itemBody.put("progress", 40);
        itemBody.put("progress_basis", "stated");
        itemBody.put("occurred_on", TODAY);
        itemBody.put("summary", "手动开始");
        MvcResult created = mockMvc.perform(post("/api/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(itemBody)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.item.progress_basis").value("stated"))
                .andReturn();
        String itemId = com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.item.id");

        mockMvc.perform(get("/api/items/" + itemId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.id").value(itemId))
                .andExpect(jsonPath("$.events.length()").value(1));

        MvcResult preview = mockMvc.perform(get("/api/reports/preview").param("preset", "this_week"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.preview.active[0].title").value("手动记录的事项"))
                .andExpect(jsonPath("$.current.has_final").value(false))
                .andReturn();
        String fingerprint = com.jayway.jsonpath.JsonPath.read(preview.getResponse().getContentAsString(), "$.preview.fingerprint");

        Map<String, Object> finalize = new LinkedHashMap<>();
        finalize.put("preset", "this_week");
        finalize.put("expected_fingerprint", fingerprint);
        MvcResult finalized = mockMvc.perform(post("/api/reports/finalize")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(finalize)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.report.version").value(1))
                .andExpect(jsonPath("$.report.file_path").value("weekly/2026-W51.md"))
                .andReturn();
        String reportId = com.jayway.jsonpath.JsonPath.read(finalized.getResponse().getContentAsString(), "$.report.id");

        mockMvc.perform(get("/api/reports/" + reportId + "/markdown"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("worklog-2026-W51.md")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.containsString("统计口径")));

        mockMvc.perform(post("/api/items/" + itemId + "/reopen")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchReturnsMatchSignals() throws Exception {
        Models.Item item = startItem("登录接口联调", "2026-12-16");
        mockMvc.perform(get("/api/agent/items/search").param("q", "登录接口联调")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verdict").value("unique_strong"))
                .andExpect(jsonPath("$.normalized_query").value("登录接口联调"))
                .andExpect(jsonPath("$.suggested_item_id").value(item.id()))
                .andExpect(jsonPath("$.candidates[0].id").value(item.id()))
                .andExpect(jsonPath("$.candidates[0].match.tier").value("title_exact"))
                .andExpect(jsonPath("$.candidates[0].match.strength").value("strong"))
                .andExpect(jsonPath("$.candidates[0].match.matched_kind").value("title"));
    }

    @Test
    void backupJsonExportsAllTables() throws Exception {
        startItem("备份测试", "2026-12-15");
        MvcResult result = mockMvc.perform(get("/api/backup/json"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("worklog-export-")))
                .andReturn();
        String exported = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(exported.contains("\"items\""));
        assertTrue(exported.contains("备份测试"));
        assertTrue(exported.contains("\"item_events\""));
    }
}
