package com.worklog.domain;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Normalizes item titles and user queries so the same thing written two ways matches.
 * Keeps + # . _ - / & because they distinguish names like C++ / C# or v1.2.
 */
public final class TitleNormalizer {
    private static final Pattern NON_NAME_CHARS = Pattern.compile("[^\\p{L}\\p{N}+#._\\-/&]");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{N}+#._\\-/&]+");
    private static final List<String> GENERIC_SUFFIXES = List.of("事项", "任务");
    private static final int MIN_LENGTH = 2;

    private TitleNormalizer() {
    }

    public static String normalize(String input) {
        if (input == null) {
            return "";
        }
        String value = Normalizer.normalize(input, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        value = NON_NAME_CHARS.matcher(value).replaceAll("");
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String suffix : GENERIC_SUFFIXES) {
                if (value.endsWith(suffix) && value.length() - suffix.length() >= MIN_LENGTH) {
                    value = value.substring(0, value.length() - suffix.length());
                    stripped = true;
                    break;
                }
            }
        }
        if (GENERIC_SUFFIXES.contains(value) || value.length() < MIN_LENGTH) {
            return "";
        }
        return value;
    }

    /** Splits a raw query on whitespace and punctuation into normalized tokens (may be empty). */
    public static List<String> tokens(String input) {
        List<String> result = new ArrayList<>();
        if (input == null) {
            return result;
        }
        String folded = Normalizer.normalize(input, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String part : TOKEN_SPLIT.split(folded)) {
            String normalized = normalize(part);
            if (!normalized.isEmpty() && !result.contains(normalized)) {
                result.add(normalized);
            }
        }
        return result;
    }
}
