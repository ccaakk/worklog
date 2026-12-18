package com.worklog.web;

import java.util.List;
import java.util.Map;

public final class ApiRequests {
    private ApiRequests() {
    }

    public record NoteRequest(String text, String clientRequestId) {
    }

    public record ConfirmRequest(List<Map<String, Object>> changes) {
    }

    public record MergeRequest(String intoItemId) {
    }

    public record ReopenRequest(String occurredOn) {
    }

    public record AgentMergeRequest(String intoItemId, String occurredOn) {
    }

    public record FinalizeRequest(String preset, String start, String end, String expectedFingerprint) {
    }

    public record ReportSkillRequest(String content) {
    }

    public record ReminderRequest(
            String text,
            String remindAt,
            String repeatKind,
            Integer repeatWeekday,
            Integer repeatDay
    ) {
    }

    public record SnoozeRequest(Integer minutes) {
    }

    public record CreateItemRequest(
            String title,
            String category,
            String status,
            Integer progress,
            String progressBasis,
            String occurredOn,
            String summary,
            String detail
    ) {
    }
}
