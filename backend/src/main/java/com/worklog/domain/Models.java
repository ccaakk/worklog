package com.worklog.domain;

import java.util.List;
import java.util.Map;

public final class Models {
    private Models() {
    }

    public record Item(
            String id,
            String title,
            String category,
            String detail,
            String status,
            Integer progress,
            String progressBasis,
            String createdAt,
            String updatedAt,
            String mergedInto
    ) {
    }

    public record ItemEvent(
            long id,
            String itemId,
            String occurredOn,
            String recordedAt,
            String kind,
            boolean activity,
            Map<String, Object> patch,
            Map<String, Object> before,
            String summary,
            String evidence,
            String noteId,
            String proposalId,
            String actor
    ) {
    }

    public record TimelineEvent(
            long id,
            String itemId,
            String occurredOn,
            String recordedAt,
            String kind,
            boolean activity,
            Map<String, Object> patch,
            Map<String, Object> before,
            String summary,
            String evidence,
            String noteId,
            String proposalId,
            String actor,
            boolean restoredFromMerge
    ) {
        public static TimelineEvent from(ItemEvent event, boolean restored) {
            return new TimelineEvent(
                    event.id(), event.itemId(), event.occurredOn(), event.recordedAt(), event.kind(),
                    event.activity(), event.patch(), event.before(), event.summary(), event.evidence(),
                    event.noteId(), event.proposalId(), event.actor(), restored
            );
        }
    }

    public record TimelineView(Item item, List<TimelineEvent> events, long total, boolean hasMore) {
    }

    public record ReplayState(
            String status,
            Integer progress,
            String progressBasis,
            String title,
            String category,
            String detail,
            String lastDoneEntryDate,
            Long lastDoneEntryEventId,
            List<ItemEvent> events,
            String canonicalId
    ) {
    }

    public record ItemState(String status, Integer progress, String progressBasis) {
    }

    public record ProposedChange(
            String id,
            String kind,
            String targetItemId,
            String occurredOn,
            String title,
            String category,
            String status,
            Integer progress,
            String progressBasis,
            String summary,
            String evidence,
            List<String> fields,
            String decision,
            String detail
    ) {
        public ProposedChange withId(String newId) {
            return new ProposedChange(newId, kind, targetItemId, occurredOn, title, category, status,
                    progress, progressBasis, summary, evidence, fields, decision, detail);
        }
    }

    public record ProposalView(
            String id,
            String noteId,
            int attempt,
            String status,
            String summary,
            String error,
            String model,
            String proposedBy,
            String confirmedVia,
            String createdAt,
            String decidedAt,
            List<ProposedChange> changes
    ) {
    }

    public record NoteView(
            String id,
            String rawText,
            String capturedAt,
            String capturedOn,
            String clientRequestId,
            String ignoredAt,
            ProposalView proposal
    ) {
    }

    public record NoteHit(
            String id,
            String rawText,
            String snippet,
            String capturedOn,
            String capturedAt
    ) {
    }

    public record NoteSearchResult(
            String query,
            List<NoteHit> notes
    ) {
    }

    public record NoteRangeResult(
            String start,
            String end,
            List<NoteView> notes,
            boolean hasMore,
            String nextAfterId
    ) {
    }

    public record StaleItem(
            String id,
            String title,
            String category,
            String detail,
            String status,
            Integer progress,
            String progressBasis,
            String createdAt,
            String updatedAt,
            String mergedInto,
            String lastActiveOn,
            int daysIdle,
            String lastSummary,
            String lastOccurredOn
    ) {
    }

    public record StaleResult(
            int days,
            String today,
            String asOf,
            List<StaleItem> items
    ) {
    }

    public record ReportSkillView(
            String kind,
            String name,
            String path,
            boolean installed,
            String updatedAt,
            Long size,
            String description,
            String content,
            String defaultContent
    ) {
    }

    public record ReportSkillImport(
            ReportSkillView skill,
            boolean created,
            String renamedFrom
    ) {
    }

    public record ReportSkillDelete(
            ReportSkillView skill,
            boolean removed
    ) {
    }

    public record SkillReveal(
            String path,
            boolean opened
    ) {
    }

    public record SkillCatalogEntry(
            String name,
            String dir,
            String path,
            String description,
            String reportKind,
            boolean worklog,
            String updatedAt,
            Long size
    ) {
    }

    public record RawChange(
            String kind,
            String targetItemId,
            String occurredOn,
            String title,
            String category,
            String status,
            Object progress,
            String progressBasis,
            String summary,
            String evidence,
            String detail
    ) {
    }

    public record RawCapture(String summary, List<RawChange> changes) {
    }

    public record ValidatedCapture(String summary, List<ProposedChange> changes) {
    }

    public record CandidateMatch(
            String tier,
            String strength,
            String matchedName,
            String matchedKind
    ) {
    }

    public record Candidate(
            String id,
            String title,
            String category,
            String status,
            Integer progress,
            String progressBasis,
            List<String> recent,
            CandidateMatch match
    ) {
    }

    public record SearchResult(
            String query,
            String normalizedQuery,
            String verdict,
            String suggestedItemId,
            List<Candidate> candidates
    ) {
    }

    public record ResolvedPeriod(
            String kind,
            String start,
            String end,
            String label,
            String fileStem
    ) {
    }

    public record ReportMetrics(
            int completed,
            int active,
            int denominator,
            Double completionRate,
            int knownProgress,
            int statedProgress,
            int estimatedProgress,
            Double avgStated,
            Double avgWithEstimates
    ) {
    }

    public record ReportEvent(
            long id,
            String occurredOn,
            String summary,
            String evidence,
            List<String> changes
    ) {
    }

    public record ReportItem(
            String itemId,
            String title,
            String category,
            String detail,
            String status,
            Integer progress,
            String progressBasis,
            String firstSeenOn,
            String doneOn,
            String lastActiveOn,
            List<ReportEvent> events
    ) {
    }

    public record ReportCategoryMetrics(
            String category,
            String categoryLabel,
            ReportMetrics metrics
    ) {
    }

    public record ReportExcludedItem(
            String itemId,
            String title,
            String status,
            String reason
    ) {
    }

    public record ReportPayload(
            String kind,
            String periodStart,
            String periodEnd,
            String periodLabel,
            String timezone,
            String generatedAt,
            ReportMetrics metrics,
            List<ReportItem> completed,
            List<ReportItem> active,
            List<ReportExcludedItem> excluded,
            List<ReportCategoryMetrics> categories,
            List<String> ruleNotes,
            String fingerprint
    ) {
        public ReportPayload {
            categories = categories == null ? List.of() : categories;
        }
    }

    public record ReportRecord(
            String id,
            String kind,
            String periodStart,
            String periodEnd,
            int version,
            String generatedAt,
            String finalizedAt,
            String fingerprint,
            ReportPayload payload,
            String markdown,
            String filePath
    ) {
    }

    public record ResolvedPeriodView(
            String preset,
            String kind,
            String start,
            String end,
            String label,
            String fileStem
    ) {
    }

    public record ReportCurrent(
            boolean hasFinal,
            boolean stale,
            boolean sameAsLatest,
            String latestId,
            Integer latestVersion
    ) {
    }

    public record ReportVersionView(
            String id,
            int version,
            String finalizedAt,
            String fingerprint,
            String filePath,
            boolean isLatest,
            boolean sameAsCurrent
    ) {
    }

    public record ReportPreviewView(
            ResolvedPeriodView period,
            ReportPayload preview,
            ReportCurrent current,
            List<ReportVersionView> versions
    ) {
    }

    public record ItemSnapshot(
            String itemId,
            String title,
            String category,
            String status,
            Integer progress,
            String progressBasis,
            String firstSeenOn,
            String doneOn
    ) {
    }

    public record ItemsAsOf(
            String asOf,
            String today,
            List<ItemSnapshot> items
    ) {
    }

    public record MergeResulting(
            String title,
            String category,
            String status,
            Integer progress,
            String progressBasis
    ) {
    }

    public record MergePreview(
            Item source,
            Item target,
            MergeResulting resulting,
            int movedEvents
    ) {
    }

    public record ReminderView(
            String id,
            String text,
            String remindAt,
            String repeatKind,
            Integer repeatWeekday,
            Integer repeatDay,
            String timeOfDay,
            String status,
            String firedForAt,
            String firedAt,
            String acknowledgedAt,
            String snoozeUntil,
            String createdAt,
            String updatedAt,
            String source
    ) {
    }

    public record ReminderInput(
            String text,
            String remindAt,
            String repeatKind,
            Integer repeatWeekday,
            Integer repeatDay
    ) {
    }
}
