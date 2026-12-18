package com.worklog;

import com.worklog.config.WorklogProperties;
import com.worklog.domain.DomainException;
import com.worklog.domain.Models;
import com.worklog.domain.ReportSkillService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReportSkillTest extends IntegrationTestBase {
    @Autowired
    private ReportSkillService reportSkills;
    @Autowired
    private WorklogProperties properties;

    private String bearer() {
        return "Bearer " + tokens.token();
    }

    private void cleanSkillsDir() throws IOException {
        Path dir = properties.skillsDirPath();
        for (String name : ReportSkillService.SKILL_NAMES.values()) {
            Path skillDir = dir.resolve(name);
            if (Files.isDirectory(skillDir)) {
                try (Stream<Path> walk = Files.walk(skillDir)) {
                    for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
    }

    @BeforeEach
    void cleanBefore() throws IOException {
        cleanSkillsDir();
    }

    @AfterEach
    void cleanAfter() throws IOException {
        cleanSkillsDir();
    }

    @Test
    void listReturnsThreeKindsWithDefaultSkeletons() {
        List<Models.ReportSkillView> skills = reportSkills.list();
        assertEquals(List.of("daily", "weekly", "monthly"),
                skills.stream().map(Models.ReportSkillView::kind).toList());
        assertEquals("worklog-daily-report", skills.get(0).name());
        assertEquals("worklog-weekly-report", skills.get(1).name());
        assertEquals("worklog-monthly-report", skills.get(2).name());
        for (Models.ReportSkillView skill : skills) {
            assertFalse(skill.installed());
            assertNull(skill.content());
            assertTrue(skill.defaultContent().contains("name: " + skill.name()));
            assertTrue(skill.defaultContent().contains("description:"));
        }
    }

    @Test
    void importNormalizesNameWritesToFixedPathAndKeepsExtraFrontmatter() throws IOException {
        String md = """
                ---
                name: 我的周报
                description: 按我的格式写周报
                argument-hint: "[本周]"
                ---

                # 我的周报

                正文
                """;
        Models.ReportSkillImport result = reportSkills.importSkill("weekly", md);

        assertTrue(result.created());
        assertEquals("我的周报", result.renamedFrom());
        assertEquals("worklog-weekly-report", result.skill().name());
        assertTrue(result.skill().installed());
        assertEquals("按我的格式写周报", result.skill().description());

        Path file = properties.skillsDirPath().resolve("worklog-weekly-report").resolve("SKILL.md");
        assertTrue(Files.isRegularFile(file));
        String saved = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(saved.startsWith(
                "---\nname: worklog-weekly-report\ndescription: 按我的格式写周报\nargument-hint: \"[本周]\"\n---\n"));
        assertTrue(saved.contains("# 我的周报"));
    }

    @Test
    void reimportOverwritesTheSameSkillWithoutCreatingANewOne() throws IOException {
        reportSkills.importSkill("daily", "---\nname: worklog-daily-report\ndescription: 旧\n---\n\n旧内容\n");
        Models.ReportSkillImport second = reportSkills.importSkill(
                "daily", "---\ndescription: 新\n---\n\n新内容\n");

        assertFalse(second.created());
        assertNull(second.renamedFrom());
        assertEquals("worklog-daily-report", second.skill().name());

        Path dir = properties.skillsDirPath();
        try (Stream<Path> entries = Files.list(dir)) {
            assertEquals(1, entries.filter(Files::isDirectory).count());
        }
        String saved = Files.readString(dir.resolve("worklog-daily-report").resolve("SKILL.md"),
                StandardCharsets.UTF_8);
        assertTrue(saved.contains("name: worklog-daily-report"));
        assertTrue(saved.contains("新内容"));
        assertFalse(saved.contains("旧内容"));
    }

    @Test
    void rejectsInvalidContent() {
        assertThrows(DomainException.class, () -> reportSkills.importSkill("daily", "   "));
        assertThrows(DomainException.class, () -> reportSkills.importSkill("weekly", "# 没有 frontmatter\n"));
        assertThrows(DomainException.class, () -> reportSkills.importSkill(
                "monthly", "---\nname: worklog-monthly-report\n---\n\n正文\n"));
        assertThrows(DomainException.class, () -> reportSkills.importSkill(
                "yearly", "---\ndescription: x\n---\n\n正文\n"));
        String huge = "---\ndescription: x\n---\n" + "a".repeat(64 * 1024);
        assertThrows(DomainException.class, () -> reportSkills.importSkill("daily", huge));
        assertTrue(reportSkills.list().stream().noneMatch(Models.ReportSkillView::installed));
    }

    @Test
    void catalogListsOnlyDirectoriesWithSkillMdAndSortsReportSkillsFirst() throws Exception {
        Path root = properties.skillsDirPath();
        Path worklogDir = root.resolve("worklog");
        Path zebraDir = root.resolve("zebra-skill");
        Path notSkillDir = root.resolve("not-a-skill");
        try {
            Files.createDirectories(worklogDir);
            Files.writeString(worklogDir.resolve("SKILL.md"),
                    "---\nname: worklog\ndescription: 记工主 skill\n---\n", StandardCharsets.UTF_8);
            Files.createDirectories(zebraDir);
            Files.writeString(zebraDir.resolve("SKILL.md"),
                    "---\nname: zebra\ndescription: 另一个 skill\n---\n", StandardCharsets.UTF_8);
            Files.createDirectories(notSkillDir);
            Files.writeString(notSkillDir.resolve("README.md"), "no SKILL.md", StandardCharsets.UTF_8);
            reportSkills.importSkill("weekly", "---\ndescription: 周报模板\n---\n正文\n");

            List<Models.SkillCatalogEntry> entries = reportSkills.listAllSkills();
            assertEquals(List.of("worklog-weekly-report", "worklog", "zebra-skill"),
                    entries.stream().map(Models.SkillCatalogEntry::dir).toList());
            assertEquals("weekly", entries.get(0).reportKind());
            assertEquals("周报模板", entries.get(0).description());
            assertTrue(entries.get(1).worklog());
            assertNull(entries.get(1).reportKind());
            assertFalse(entries.get(2).worklog());
            assertNull(entries.get(2).reportKind());
            assertEquals("另一个 skill", entries.get(2).description());

            mockMvc.perform(get("/api/skills"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.dir").value(root.toString()))
                    .andExpect(jsonPath("$.skills.length()").value(3))
                    .andExpect(jsonPath("$.skills[0].dir").value("worklog-weekly-report"))
                    .andExpect(jsonPath("$.skills[0].report_kind").value("weekly"))
                    .andExpect(jsonPath("$.skills[1].dir").value("worklog"))
                    .andExpect(jsonPath("$.skills[1].worklog").value(true));
        } finally {
            for (Path dir : List.of(worklogDir, zebraDir, notSkillDir)) {
                if (Files.isDirectory(dir)) {
                    try (Stream<Path> walk = Files.walk(dir)) {
                        for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                            Files.deleteIfExists(path);
                        }
                    }
                }
            }
        }
    }

    @Test
    void deleteRemovesReportSkillFolderAndReturnsToNotInstalled() throws Exception {
        reportSkills.importSkill("daily", "---\ndescription: 日报\n---\n正文\n");
        Path dir = properties.skillsDirPath().resolve("worklog-daily-report");
        assertTrue(Files.isDirectory(dir));

        mockMvc.perform(delete("/api/report-skills/daily"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed").value(true))
                .andExpect(jsonPath("$.skill.kind").value("daily"))
                .andExpect(jsonPath("$.skill.installed").value(false));
        assertFalse(Files.exists(dir));
        assertFalse(reportSkills.list().get(0).installed());

        mockMvc.perform(delete("/api/report-skills/daily"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed").value(false));
        mockMvc.perform(delete("/api/report-skills/yearly"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void revealReturnsPathAndRejectsMissingOrInvalidTargets() throws Exception {
        mockMvc.perform(post("/api/report-skills/daily/reveal"))
                .andExpect(status().isBadRequest());

        reportSkills.importSkill("daily", "---\ndescription: 日报\n---\n正文\n");
        String skillFile = properties.skillsDirPath().resolve("worklog-daily-report").resolve("SKILL.md").toString();

        mockMvc.perform(post("/api/report-skills/daily/reveal"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value(skillFile))
                .andExpect(jsonPath("$.opened").value(false));

        mockMvc.perform(post("/api/skills/worklog-daily-report/reveal"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value(skillFile))
                .andExpect(jsonPath("$.opened").value(false));

        mockMvc.perform(post("/api/skills/no-such-skill/reveal"))
                .andExpect(status().isBadRequest());
        assertThrows(DomainException.class, () -> reportSkills.resolveSkillDir("../outside"));
        assertThrows(DomainException.class, () -> reportSkills.resolveSkillDir("a/b"));
        assertThrows(DomainException.class, () -> reportSkills.resolveSkillDir("a\\b"));
        assertThrows(DomainException.class, () -> reportSkills.resolveSkillDir(".."));
        assertThrows(DomainException.class, () -> reportSkills.resolveSkillDir(" "));
    }

    @Test
    void endpointsRequireTokenForAgentAndImportThroughWeb() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", "---\nname: 日报草稿\ndescription: 每日小结\n---\n\n# 日报\n");
        String payload = json.writeValueAsString(body);

        mockMvc.perform(get("/api/report-skills"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skills.length()").value(3))
                .andExpect(jsonPath("$.skills[0].kind").value("daily"))
                .andExpect(jsonPath("$.skills[0].default_content").isString());

        mockMvc.perform(get("/api/agent/report-skills"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/agent/report-skills/daily")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/agent/report-skills/daily")
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(true))
                .andExpect(jsonPath("$.renamed_from").value("日报草稿"))
                .andExpect(jsonPath("$.skill.name").value("worklog-daily-report"))
                .andExpect(jsonPath("$.skill.installed").value(true));

        mockMvc.perform(get("/api/agent/report-skills").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skills[0].installed").value(true))
                .andExpect(jsonPath("$.skills[0].description").value("每日小结"));

        mockMvc.perform(post("/api/report-skills/weekly")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skill.name").value("worklog-weekly-report"));

        mockMvc.perform(post("/api/report-skills/yearly")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/report-skills/daily")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"\"}"))
                .andExpect(status().isBadRequest());
    }
}
