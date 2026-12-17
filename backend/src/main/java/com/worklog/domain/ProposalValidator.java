package com.worklog.domain;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class ProposalValidator {
    private static final Pattern PERCENT = Pattern.compile("(\\d{1,3})(?:\\s*[%％])");
    private static final Pattern CHINESE_PERCENT = Pattern.compile("百分之\\s*([零〇一二两三四五六七八九十百\\d]+)");
    private static final Pattern CHENG = Pattern.compile("([零〇一二两三四五六七八九十\\d]+)\\s*成");

    private final LedgerService ledger;

    public ProposalValidator(LedgerService ledger) {
        this.ledger = ledger;
    }

    static String normalizeFragment(String text) {
        return text
                .replaceAll("[\\s　]+", "")
                .replaceAll("[“”\"'‘’「」『』【】]", "")
                .replaceAll("[，,。.！!？?；;：:、]", "")
                .toLowerCase(Locale.ROOT);
    }

    static boolean evidenceExists(String evidence, String note) {
        String needle = normalizeFragment(evidence);
        if (needle.length() < 2) {
            return false;
        }
        return normalizeFragment(note).contains(needle);
    }

    private static Integer chineseNumber(String input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        if (input.matches("^\\d+$")) {
            return Integer.parseInt(input);
        }
        Map<Character, Integer> digits = Map.ofEntries(
                Map.entry('零', 0), Map.entry('〇', 0), Map.entry('一', 1), Map.entry('二', 2),
                Map.entry('两', 2), Map.entry('三', 3), Map.entry('四', 4), Map.entry('五', 5),
                Map.entry('六', 6), Map.entry('七', 7), Map.entry('八', 8), Map.entry('九', 9)
        );
        int total = 0;
        int current = 0;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (digits.containsKey(ch)) {
                current = digits.get(ch);
            } else if (ch == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (ch == '百') {
                total += (current == 0 ? 1 : current) * 100;
                current = 0;
            } else {
                return null;
            }
        }
        return total + current;
    }

    public static boolean progressStatedIn(String evidence, int value) {
        List<Integer> found = new ArrayList<>();
        Matcher percent = PERCENT.matcher(evidence);
        while (percent.find()) {
            found.add(Integer.parseInt(percent.group(1)));
        }
        Matcher chinese = CHINESE_PERCENT.matcher(evidence);
        while (chinese.find()) {
            Integer parsed = chineseNumber(chinese.group(1));
            if (parsed != null) {
                found.add(parsed);
            }
        }
        Matcher cheng = CHENG.matcher(evidence);
        while (cheng.find()) {
            Integer parsed = chineseNumber(cheng.group(1));
            if (parsed != null) {
                found.add(parsed * 10);
            }
        }
        for (Integer item : found) {
            if (Math.abs(item - value) < 0.001) {
                return true;
            }
        }
        return false;
    }

    private static String text(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }

    public Models.ValidatedCapture validateCapture(Models.RawCapture raw, String noteText, String today) {
        List<Models.RawChange> rawChanges = raw == null || raw.changes() == null ? List.of() : raw.changes();
        if (rawChanges.size() > 8) {
            throw new DomainException("一次记录涉及的事项太多，请分成几条提交");
        }
        List<Models.ProposedChange> changes = new ArrayList<>();
        for (Models.RawChange item : rawChanges) {
            if (item == null) {
                throw new DomainException("整理结果中的变更类型无法识别");
            }
            String kind = "create".equals(item.kind()) ? "create" : "update".equals(item.kind()) ? "update" : null;
            if (kind == null) {
                throw new DomainException("整理结果中的变更类型无法识别");
            }
            String evidence = text(item.evidence(), 500);
            if (evidence == null || !evidenceExists(evidence, noteText)) {
                throw new DomainException("整理结果引用了原话中不存在的依据，已拦下，请重试");
            }
            String occurredOn = text(item.occurredOn(), 10);
            if (occurredOn == null) {
                occurredOn = "";
            }
            if (!TimeService.isDateString(occurredOn)) {
                throw new DomainException("整理结果中的日期无法识别，请重试");
            }
            if (occurredOn.compareTo(today) > 0) {
                throw new DomainException("整理结果把工作记到了未来；计划请在事项页手工记作“计划中”");
            }

            String targetId = null;
            if (kind.equals("update")) {
                String rawTarget = text(item.targetItemId(), 100);
                if (rawTarget == null) {
                    throw new DomainException("整理结果没有说明更新哪个已有事项，请重试");
                }
                targetId = ledger.resolveCanonicalId(rawTarget);
                ledger.resolveItem(targetId);
            }

            String status = null;
            if (item.status() != null && !item.status().isBlank()) {
                if (!LedgerService.STATUSES.contains(item.status())) {
                    throw new DomainException("整理结果给出了无法识别的状态");
                }
                status = item.status();
            }

            Integer progress = null;
            if (item.progress() != null) {
                if (!(item.progress() instanceof Number number) || !Double.isFinite(number.doubleValue())) {
                    throw new DomainException("整理结果中的进度不是数字");
                }
                long rounded = Math.round(number.doubleValue());
                if (rounded < 0 || rounded > 100) {
                    throw new DomainException("整理结果中的进度超出 0–100");
                }
                progress = (int) rounded;
            }
            String basis = null;
            if (progress != null) {
                basis = "stated".equals(item.progressBasis()) ? "stated" : "confirmed_estimate";
                if (basis.equals("stated") && !progressStatedIn(evidence, progress)) {
                    basis = "confirmed_estimate";
                }
            }

            String title = text(item.title(), 120);
            String category = text(item.category(), 40);
            String detail = text(item.detail(), 2000);
            String summary = text(item.summary(), 300);
            if (summary == null) {
                summary = "";
            }
            List<String> fields = new ArrayList<>();

            if (kind.equals("create")) {
                if (title == null) {
                    throw new DomainException("整理结果中的新事项没有名称");
                }
                fields.add("title");
                if (category != null) {
                    fields.add("category");
                }
                if (detail != null) {
                    fields.add("detail");
                }
                if (status != null && !status.equals("planned")) {
                    fields.add("status");
                }
                if (progress != null) {
                    fields.add("progress");
                }
                if (!summary.isEmpty()) {
                    fields.add("summary");
                }
                changes.add(new Models.ProposedChange(null, kind, null, occurredOn, title, category,
                        status != null ? status : "in_progress", progress, basis, summary, evidence, fields, null, detail));
            } else {
                if (title != null) {
                    fields.add("title");
                }
                if (category != null) {
                    fields.add("category");
                }
                if (detail != null) {
                    fields.add("detail");
                }
                if (status != null) {
                    fields.add("status");
                }
                if (progress != null) {
                    fields.add("progress");
                }
                if (!summary.isEmpty()) {
                    fields.add("summary");
                }
                if (fields.isEmpty()) {
                    continue;
                }
                changes.add(new Models.ProposedChange(null, kind, targetId, occurredOn, title, category,
                        status, progress, basis, summary, evidence, fields, null, detail));
            }
        }
        String summary = text(raw == null ? null : raw.summary(), 300);
        if (summary == null) {
            summary = changes.isEmpty() ? "原话已保存，没有需要记账的改动" : "整理了 " + changes.size() + " 项变更建议";
        }
        return new Models.ValidatedCapture(summary, changes);
    }

    private static final List<String> TIER_ORDER = List.of(
            "title_exact", "alias_exact", "title_contains", "alias_contains", "keyword", "recent"
    );

    private record NameEntry(String name, String normalized, boolean currentTitle) {
    }

    private record Scored(
            Models.Item item,
            String tier,
            String strength,
            String matchedName,
            String matchedKind,
            int score,
            double ageDays
    ) {
    }

    public Models.SearchResult search(String query, int requestedLimit) {
        int limit = Math.max(1, Math.min(requestedLimit, 50));
        String rawQuery = query == null ? "" : query.trim();
        String normalizedQuery = TitleNormalizer.normalize(rawQuery);
        List<String> queryTokens = TitleNormalizer.tokens(rawQuery);
        Set<String> queryGrams = grams(normalizedQuery);
        int keywordThreshold = Math.min(2, queryGrams.size());

        List<Models.Item> items = ledger.listItems(false);
        Map<String, Models.Item> activeById = new LinkedHashMap<>();
        for (Models.Item item : items) {
            activeById.put(item.id(), item);
        }

        Map<String, Map<String, NameEntry>> namesByCanonical = new LinkedHashMap<>();
        for (Models.Item item : items) {
            addName(namesByCanonical, item.id(), item.title(), item.title());
        }
        Map<String, String> canonicalCache = new LinkedHashMap<>();
        for (LedgerService.ItemNameRow row : ledger.listItemNames()) {
            String canonical = canonicalCache.computeIfAbsent(row.itemId(), ledger::resolveCanonicalId);
            Models.Item active = activeById.get(canonical);
            if (active != null) {
                addName(namesByCanonical, canonical, active.title(), row.name());
            }
        }

        Instant now = Instant.now();
        List<Scored> scored = new ArrayList<>();
        for (Models.Item item : items) {
            String bestTier = null;
            String bestName = null;
            String bestKind = null;
            int bestOverlap = 0;
            for (NameEntry entry : namesByCanonical.getOrDefault(item.id(), Map.of()).values()) {
                int overlap = overlap(queryGrams, grams(entry.normalized()));
                String tier = tierOf(normalizedQuery, queryTokens, entry, overlap, keywordThreshold);
                if (tier != null && better(tier, overlap, bestTier, bestOverlap)) {
                    bestTier = tier;
                    bestName = entry.name();
                    bestKind = entry.currentTitle() ? "title" : "alias";
                    bestOverlap = overlap;
                }
            }
            String tier = bestTier == null ? "recent" : bestTier;
            String strength = bestTier == null ? "weak" : (tierRank(tier) <= 1 ? "strong" : "medium");
            double ageDays = 0;
            try {
                ageDays = Math.max(0, Duration.between(Instant.parse(item.updatedAt()), now).toMillis() / 86400000.0);
            } catch (Exception ignored) {
                // Keep zero age for legacy timestamps.
            }
            int recency = switch (item.status()) {
                case "in_progress", "blocked" -> 2;
                case "dropped" -> 0;
                default -> 1;
            };
            scored.add(new Scored(item, tier, strength, bestName, bestKind, bestOverlap * 4 + recency, ageDays));
        }

        Comparator<Scored> byMatch = (a, b) -> {
            int rank = Integer.compare(tierRank(a.tier()), tierRank(b.tier()));
            if (rank != 0) {
                return rank;
            }
            if (a.score() != b.score()) {
                return Integer.compare(b.score(), a.score());
            }
            return Double.compare(a.ageDays(), b.ageDays());
        };
        Comparator<Scored> byAge = (a, b) -> Double.compare(a.ageDays(), b.ageDays());
        List<Scored> literal = scored.stream().filter(s -> !s.tier().equals("recent")).sorted(byMatch).toList();
        List<Scored> recentOnly = scored.stream().filter(s -> s.tier().equals("recent")).sorted(byAge).toList();

        List<Scored> strong = literal.stream().filter(s -> s.strength().equals("strong")).toList();
        String verdict;
        String suggested = null;
        if (strong.size() == 1) {
            verdict = "unique_strong";
            suggested = strong.get(0).item().id();
        } else if (strong.size() > 1) {
            verdict = "multiple_strong";
        } else if (!literal.isEmpty()) {
            verdict = "fuzzy_only";
        } else {
            verdict = "none";
        }

        List<Scored> chosen = new ArrayList<>();
        for (Scored entry : literal) {
            if (chosen.size() >= limit) {
                break;
            }
            chosen.add(entry);
        }
        for (Scored entry : recentOnly) {
            if (chosen.size() >= limit + 5) {
                break;
            }
            chosen.add(entry);
        }

        List<Models.Candidate> candidates = new ArrayList<>();
        for (Scored entry : chosen) {
            Models.Item item = entry.item();
            List<String> recent = ledger.getGroupEvents(item.id()).stream()
                    .filter(event -> !event.kind().equals("merge") && event.summary() != null && !event.summary().isEmpty())
                    .map(event -> event.occurredOn() + " " + event.summary())
                    .toList();
            if (recent.size() > 3) {
                recent = recent.subList(recent.size() - 3, recent.size());
            }
            candidates.add(new Models.Candidate(item.id(), item.title(), item.category(), item.status(),
                    item.progress(), item.progressBasis(), recent,
                    new Models.CandidateMatch(entry.tier(), entry.strength(), entry.matchedName(), entry.matchedKind())));
        }
        return new Models.SearchResult(rawQuery, normalizedQuery, verdict, suggested, candidates);
    }

    private static void addName(Map<String, Map<String, NameEntry>> namesByCanonical,
                                String canonicalId, String displayTitle, String name) {
        String normalized = TitleNormalizer.normalize(name);
        if (normalized.isEmpty()) {
            return;
        }
        boolean current = normalized.equals(TitleNormalizer.normalize(displayTitle));
        Map<String, NameEntry> bucket = namesByCanonical.computeIfAbsent(canonicalId, key -> new LinkedHashMap<>());
        NameEntry existing = bucket.get(normalized);
        if (existing == null || (current && !existing.currentTitle())) {
            bucket.put(normalized, new NameEntry(name, normalized, current));
        }
    }

    private static String tierOf(String normalizedQuery, List<String> queryTokens, NameEntry entry,
                                 int overlap, int keywordThreshold) {
        if (normalizedQuery.isEmpty()) {
            return null;
        }
        if (entry.normalized().equals(normalizedQuery)) {
            return entry.currentTitle() ? "title_exact" : "alias_exact";
        }
        if (containsMatch(normalizedQuery, queryTokens, entry.normalized())) {
            return entry.currentTitle() ? "title_contains" : "alias_contains";
        }
        if (keywordThreshold > 0 && overlap >= keywordThreshold) {
            return "keyword";
        }
        return null;
    }

    private static boolean better(String tier, int overlap, String bestTier, int bestOverlap) {
        if (bestTier == null) {
            return true;
        }
        int rank = Integer.compare(tierRank(tier), tierRank(bestTier));
        return rank != 0 ? rank < 0 : overlap > bestOverlap;
    }

    private static int tierRank(String tier) {
        int rank = TIER_ORDER.indexOf(tier);
        return rank < 0 ? TIER_ORDER.size() : rank;
    }

    private static boolean containsMatch(String normalizedQuery, List<String> tokens, String target) {
        if (target.contains(normalizedQuery)) {
            return true;
        }
        if (tokens.size() < 2) {
            return false;
        }
        for (String token : tokens) {
            if (!target.contains(token)) {
                return false;
            }
        }
        return true;
    }

    private static int overlap(Set<String> left, Set<String> right) {
        int count = 0;
        for (String gram : left) {
            if (right.contains(gram)) {
                count += 1;
            }
        }
        return count;
    }

    private static Set<String> grams(String normalized) {
        Set<String> result = new LinkedHashSet<>();
        for (int i = 0; i < normalized.length() - 1; i++) {
            result.add(normalized.substring(i, i + 2));
        }
        return result;
    }
}
