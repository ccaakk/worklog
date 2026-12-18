package com.worklog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.worklog.config.AgentTokenProvider;
import com.worklog.domain.LedgerService;
import com.worklog.domain.Models;
import com.worklog.domain.ProposalService;
import com.worklog.domain.ProposalValidator;
import com.worklog.domain.ReminderService;
import com.worklog.domain.ReportService;
import com.worklog.domain.TimeService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.function.Consumer;

@SpringBootTest
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {
    protected static final String TODAY = "2026-12-17";
    protected static final String TZ = "Asia/Shanghai";

    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected LedgerService ledger;
    @Autowired
    protected ProposalService proposals;
    @Autowired
    protected ProposalValidator validator;
    @Autowired
    protected ReportService reports;
    @Autowired
    protected ReminderService reminders;
    @Autowired
    protected TimeService time;
    @Autowired
    protected AgentTokenProvider tokens;
    @Autowired
    protected ObjectMapper json;
    @Autowired
    protected MockMvc mockMvc;

    private long clock = 0;

    @BeforeEach
    void cleanDatabase() {
        clock = 0;
        for (String table : new String[]{"reports", "item_names", "item_aliases", "item_events", "items",
                "proposal_changes", "proposals", "notes", "reminders"}) {
            jdbc.execute("DELETE FROM " + table);
        }
        jdbc.execute("DELETE FROM sqlite_sequence");
    }

    protected String recorded() {
        clock += 1;
        return TimeService.formatIso(Instant.parse("2026-12-17T10:00:00Z").plusSeconds(clock));
    }

    protected Models.ResolvedPeriod week() {
        return TimeService.resolvePeriod("this_week", TODAY, null, null);
    }

    protected Models.ResolvedPeriod month() {
        return TimeService.resolvePeriod("this_month", TODAY, null, null);
    }

    protected Models.Item startItem(String title, String occurredOn, String status, Integer progress, String basis) {
        LedgerService.CreateItemInput input = new LedgerService.CreateItemInput();
        input.title = title;
        input.category = "测试项目";
        input.status = status == null ? "in_progress" : status;
        input.progress = progress;
        input.progressBasis = progress == null ? null : (basis == null ? "stated" : basis);
        input.occurredOn = occurredOn;
        input.summary = "开始 " + title;
        return ledger.createItem(input, recorded());
    }

    protected Models.Item startItem(String title, String occurredOn) {
        return startItem(title, occurredOn, "in_progress", null, null);
    }

    protected Models.Item startItem(String title, String occurredOn, String status) {
        return startItem(title, occurredOn, status, null, null);
    }

    protected Models.Item startItem(String title, String occurredOn, String status, Integer progress) {
        return startItem(title, occurredOn, status, progress, null);
    }

    protected LedgerService.UpdateResult record(String itemId, String occurredOn,
                                                Consumer<LedgerService.UpdateItemInput> customizer) {
        LedgerService.UpdateItemInput input = new LedgerService.UpdateItemInput();
        input.occurredOn = occurredOn;
        customizer.accept(input);
        return ledger.updateItem(itemId, input, recorded());
    }
}
