package com.worklog;

import com.worklog.domain.TitleNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class TitleNormalizerTest {
    @Test
    void foldsWidthCaseWhitespaceAndPunctuation() {
        assertEquals("登录接口联调", TitleNormalizer.normalize(" 登录 接口 联调！ "));
        assertEquals("c++", TitleNormalizer.normalize("Ｃ＋＋"));
        assertEquals("login_api", TitleNormalizer.normalize("Login_API"));
    }

    @Test
    void keepsDistinguishingSymbols() {
        assertNotEquals(TitleNormalizer.normalize("C++"), TitleNormalizer.normalize("C#"));
        assertEquals("v1.2", TitleNormalizer.normalize("V1.2"));
        assertEquals("a/b", TitleNormalizer.normalize("A/B"));
    }

    @Test
    void stripsTrailingGenericSuffixOnly() {
        assertEquals("登录联调", TitleNormalizer.normalize("登录联调任务"));
        assertEquals("登录联调", TitleNormalizer.normalize("登录联调事项"));
        assertEquals("任务调度系统", TitleNormalizer.normalize("任务调度系统"));
        assertEquals("事项管理后台", TitleNormalizer.normalize("事项管理后台"));
    }

    @Test
    void rejectsTooShortOrGenericOnlyInput() {
        assertEquals("", TitleNormalizer.normalize("A"));
        assertEquals("", TitleNormalizer.normalize("事项"));
        assertEquals("", TitleNormalizer.normalize("任务"));
        assertEquals("", TitleNormalizer.normalize("  ，。 "));
    }

    @Test
    void splitsQueryIntoNormalizedTokens() {
        assertEquals(List.of("登录", "联调"), TitleNormalizer.tokens("登录 联调"));
        assertEquals(List.of("登录", "联调"), TitleNormalizer.tokens("登录，联调！"));
        assertEquals(List.of(), TitleNormalizer.tokens("   "));
    }
}
