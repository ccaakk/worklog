package com.worklog.domain;

import com.worklog.config.FileRevealer;
import com.worklog.config.WorklogProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Imports user-designed report skills (daily/weekly/monthly) into the user-level Claude Code
 * skills directory. Each kind maps to one fixed skill name, so importing again replaces the
 * same SKILL.md instead of creating a new skill.
 */
@Service
public class ReportSkillService {
    public static final int MAX_CONTENT_CHARS = 64 * 1024;

    public static final List<String> KINDS = List.of("daily", "weekly", "monthly");
    public static final Map<String, String> SKILL_NAMES = Map.of(
            "daily", "worklog-daily-report",
            "weekly", "worklog-weekly-report",
            "monthly", "worklog-monthly-report"
    );

    private static final Pattern FRONTMATTER_LINE = Pattern.compile("^([A-Za-z0-9_-]+)\\s*:\\s*(.*)$");
    private static final Comparator<Models.SkillCatalogEntry> CATALOG_ORDER =
            Comparator.comparingInt(ReportSkillService::catalogRank)
                    .thenComparing(entry -> entry.dir().toLowerCase());

    private final WorklogProperties properties;
    private final FileRevealer revealer;

    public ReportSkillService(WorklogProperties properties, FileRevealer revealer) {
        this.properties = properties;
        this.revealer = revealer;
    }

    private record Frontmatter(List<String> lines, String body, String name, String description) {
    }

    public List<Models.ReportSkillView> list() {
        List<Models.ReportSkillView> views = new ArrayList<>();
        for (String kind : KINDS) {
            views.add(view(kind));
        }
        return views;
    }

    public Models.ReportSkillImport importSkill(String kind, String rawContent) {
        String name = nameOf(kind);
        if (rawContent == null || rawContent.trim().isEmpty()) {
            throw new DomainException("SKILL.md 内容不能为空");
        }
        String content = rawContent.replace("\r\n", "\n").replace('\r', '\n');
        if (content.length() > MAX_CONTENT_CHARS) {
            throw new DomainException("SKILL.md 不能超过 64KB");
        }
        Frontmatter parsed = parseFrontmatter(content);
        if (parsed == null) {
            throw new DomainException("缺少 frontmatter：SKILL.md 开头需要 --- 包起来的 name 和 description");
        }
        if (parsed.description() == null || parsed.description().isBlank()) {
            throw new DomainException("SKILL.md 的 frontmatter 需要非空的 description");
        }
        String renamedFrom = parsed.name() == null || parsed.name().isBlank() || parsed.name().equals(name)
                ? null : parsed.name();
        String rewritten = rewriteName(parsed, name);

        Path file = skillFile(name);
        boolean existed = Files.isRegularFile(file);
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), ".SKILL-", ".tmp");
            try {
                Files.writeString(temp, rewritten, StandardCharsets.UTF_8);
                try {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("写入报告 skill 失败：" + ex.getMessage(), ex);
        }
        return new Models.ReportSkillImport(view(kind), !existed, renamedFrom);
    }

    public String skillsDir() {
        return properties.skillsDirPath().toString();
    }

    /**
     * All installed Claude Code skills under the user-level skills directory: one entry per direct
     * subdirectory that contains a SKILL.md (what Claude Code itself treats as a skill).
     */
    public List<Models.SkillCatalogEntry> listAllSkills() {
        Path root = properties.skillsDirPath();
        List<Models.SkillCatalogEntry> entries = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return entries;
        }
        try (Stream<Path> children = Files.list(root)) {
            for (Path child : children.sorted().toList()) {
                if (!Files.isDirectory(child)) {
                    continue;
                }
                Path file = child.resolve("SKILL.md");
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String dirName = child.getFileName().toString();
                String name = dirName;
                String description = null;
                String updatedAt = null;
                Long size = null;
                try {
                    Frontmatter parsed = parseFrontmatter(Files.readString(file, StandardCharsets.UTF_8));
                    if (parsed != null) {
                        if (parsed.name() != null && !parsed.name().isBlank()) {
                            name = parsed.name();
                        }
                        description = parsed.description();
                    }
                    updatedAt = TimeService.formatIso(Files.getLastModifiedTime(file).toInstant());
                    size = Files.size(file);
                } catch (IOException ex) {
                    // Keep the entry visible even if reading it failed.
                }
                entries.add(new Models.SkillCatalogEntry(
                        name, dirName, file.toString(), description,
                        reportKindOf(dirName), "worklog".equals(dirName), updatedAt, size
                ));
            }
        } catch (IOException ex) {
            throw new IllegalStateException("读取 skill 目录失败：" + ex.getMessage(), ex);
        }
        entries.sort(CATALOG_ORDER);
        return entries;
    }

    /** Delete one of the three fixed report skills (whole skill folder) so the tab returns to 未导入. */
    public Models.ReportSkillDelete deleteSkill(String kind) {
        String name = nameOf(kind);
        Path dir = resolveSkillDir(name);
        if (!Files.isDirectory(dir)) {
            return new Models.ReportSkillDelete(view(kind), false);
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("删除报告 skill 失败：" + ex.getMessage(), ex);
        }
        return new Models.ReportSkillDelete(view(kind), true);
    }

    public Models.SkillReveal revealReportSkill(String kind) {
        Path file = skillFile(nameOf(kind));
        if (!Files.isRegularFile(file)) {
            throw new DomainException("这个模板还没导入，没有可打开的文件");
        }
        return new Models.SkillReveal(file.toString(), revealer.reveal(file));
    }

    public Models.SkillReveal revealSkill(String dirName) {
        Path file = resolveSkillDir(dirName).resolve("SKILL.md");
        if (!Files.isRegularFile(file)) {
            throw new DomainException("skill 不存在");
        }
        return new Models.SkillReveal(file.toString(), revealer.reveal(file));
    }

    /** Resolve a direct child directory name under the skills root, rejecting path traversal. */
    public Path resolveSkillDir(String dirName) {
        if (dirName == null || dirName.isBlank()
                || dirName.equals(".") || dirName.equals("..")
                || dirName.contains("/") || dirName.contains("\\")) {
            throw new DomainException("skill 目录名不合法");
        }
        Path root = properties.skillsDirPath();
        Path resolved = root.resolve(dirName).normalize();
        if (!root.equals(resolved.getParent())) {
            throw new DomainException("skill 目录名不合法");
        }
        return resolved;
    }

    private static int catalogRank(Models.SkillCatalogEntry entry) {
        if (entry.reportKind() != null) {
            return KINDS.indexOf(entry.reportKind());
        }
        return entry.worklog() ? KINDS.size() : KINDS.size() + 1;
    }

    private static String reportKindOf(String dirName) {
        for (Map.Entry<String, String> entry : SKILL_NAMES.entrySet()) {
            if (entry.getValue().equals(dirName)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static String nameOf(String kind) {
        String name = kind == null ? null : SKILL_NAMES.get(kind);
        if (name == null) {
            throw new DomainException("报告类型无法识别");
        }
        return name;
    }

    private Path skillFile(String name) {
        return properties.skillsDirPath().resolve(name).resolve("SKILL.md");
    }

    private Models.ReportSkillView view(String kind) {
        String name = nameOf(kind);
        Path file = skillFile(name);
        boolean installed = Files.isRegularFile(file);
        String content = null;
        String updatedAt = null;
        String description = null;
        Long size = null;
        if (installed) {
            try {
                content = Files.readString(file, StandardCharsets.UTF_8);
                updatedAt = TimeService.formatIso(Files.getLastModifiedTime(file).toInstant());
                size = Files.size(file);
                Frontmatter parsed = parseFrontmatter(content);
                description = parsed == null ? null : parsed.description();
            } catch (IOException ex) {
                throw new IllegalStateException("读取报告 skill 失败：" + ex.getMessage(), ex);
            }
        }
        return new Models.ReportSkillView(kind, name, file.toString(), installed, updatedAt, size,
                description, content, defaultContent(kind));
    }

    private static Frontmatter parseFrontmatter(String content) {
        String[] lines = content.split("\n", -1);
        if (lines.length < 3 || !lines[0].trim().equals("---")) {
            return null;
        }
        int close = -1;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].trim().equals("---")) {
                close = i;
                break;
            }
        }
        if (close < 0) {
            return null;
        }
        List<String> front = new ArrayList<>();
        String name = null;
        String description = null;
        for (int i = 1; i < close; i++) {
            String line = lines[i];
            front.add(line);
            Matcher matcher = FRONTMATTER_LINE.matcher(line);
            if (matcher.matches()) {
                String key = matcher.group(1);
                String value = unquote(matcher.group(2).trim());
                if (key.equals("name")) {
                    name = value;
                } else if (key.equals("description")) {
                    description = value;
                }
            }
        }
        String body = String.join("\n", Arrays.copyOfRange(lines, close + 1, lines.length));
        return new Frontmatter(front, body, name, description);
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1).trim();
            }
        }
        return value;
    }

    private static String rewriteName(Frontmatter frontmatter, String canonical) {
        List<String> lines = new ArrayList<>();
        boolean replaced = false;
        for (String line : frontmatter.lines()) {
            Matcher matcher = FRONTMATTER_LINE.matcher(line);
            if (matcher.matches() && matcher.group(1).equals("name")) {
                lines.add("name: " + canonical);
                replaced = true;
            } else {
                lines.add(line);
            }
        }
        if (!replaced) {
            lines.add(0, "name: " + canonical);
        }
        StringBuilder out = new StringBuilder("---\n");
        for (String line : lines) {
            out.append(line).append('\n');
        }
        out.append("---\n").append(frontmatter.body());
        if (!frontmatter.body().endsWith("\n")) {
            out.append('\n');
        }
        return out.toString();
    }

    private static String defaultContent(String kind) {
        return switch (kind) {
            case "daily" -> DAILY_SKELETON;
            case "weekly" -> WEEKLY_SKELETON;
            case "monthly" -> MONTHLY_SKELETON;
            default -> throw new DomainException("报告类型无法识别");
        };
    }

    private static final String CLI_HELPER = """
            ```bash
            wl() { local b="$HOME/.claude/skills/worklog/scripts"; if [ -x "$b/worklog" ]; then "$b/worklog" "$@"; else node "$b/worklog.mjs" "$@"; fi; }
            wl service ensure
            wl status
            %s
            ```
            """;

    private static final String COMMON_RULES = """
            - 数字只引用 `report-preview` 返回的内容：`completion_rate` 为 `null` 时写“不适用（本期计入的事项为 0）”；进度来自 `progress`，`progress_basis=confirmed_estimate` 必须标“估算”，为空写“未评估”；平均进度分清明确值和含估算两种口径。
            - 可引用 `events[].evidence` 作为依据，不要大段贴原始 JSON；不自行加减事项或重算口径。
            - 没有已确认的记录就如实说明，不要编。
            - 只读：不调用 `save-note`、`submit-proposal`、`confirm`，不改任何事项；需要定稿存档时交给 `/worklog` skill。
            """;

    private static final String DAILY_SKELETON = """
            ---
            name: worklog-daily-report
            description: 根据记工（worklog）里已确认的记录整理当日工作日报。当用户说“今天做了什么/写日报/生成今天的日报/整理今日工作”时使用。
            argument-hint: "[日期 YYYY-MM-DD，默认今天]"
            ---

            # 日报：把一天的工作整理成日报

            只读记工里已经确认的记录，整理成中文日报草稿；不改账、不出入账建议。

            ## 取数

            每次 Bash 调用先在开头定义 `wl` 函数（安装版有包装脚本；仓库模式没有时回退到 node）：

            %s
            - 先 `wl status` 取 `today`；`--start` 填当天，`--end` 填次日（半开区间）。用户给了日期就换成那天的起止。

            ## 怎么写

            - 建议分节：**今天完成了什么 / 还在推进的事 / 卡住或受阻的事 / 明天的打算（用户没提就不写）**。
            %s
            """.formatted(
            CLI_HELPER.formatted("wl report-preview --preset custom --start 2026-12-18 --end 2026-12-19"),
            COMMON_RULES);

    private static final String WEEKLY_SKELETON = """
            ---
            name: worklog-weekly-report
            description: 根据记工（worklog）里已确认的记录整理本周或上周周报。当用户说“这周做了什么/写周报/生成周报/整理本周工作”时使用。
            argument-hint: "[本周 | 上周 | 起止日期]"
            ---

            # 周报：把一周的工作整理成周报

            只读记工里已经确认的记录，整理成中文周报草稿；不改账、不出入账建议。

            ## 取数

            每次 Bash 调用先在开头定义 `wl` 函数（安装版有包装脚本；仓库模式没有时回退到 node）：

            %s
            - 本周用 `--preset this_week`，上周用 `--preset last_week`；用户给了起止日期就用 `--preset custom --start YYYY-MM-DD --end YYYY-MM-DD`（结束日不含）。

            ## 怎么写

            - 建议分节：**本周完成 / 在推进 / 受阻或风险 / 未计入但值得说明 / 下周计划（用户没提就不写）**。
            - 完成率写成“完成率 X%%（完成 A 项 ÷ 计入 B 项）”；被 `excluded` 排除的事项不要算进完成率。
            %s
            """.formatted(
            CLI_HELPER.formatted("wl report-preview --preset this_week"),
            COMMON_RULES);

    private static final String MONTHLY_SKELETON = """
            ---
            name: worklog-monthly-report
            description: 根据记工（worklog）里已确认的记录整理本月或上月月报。当用户说“这个月做了什么/写月报/生成月报/整理本月工作”时使用。
            argument-hint: "[本月 | 上月 | 起止日期]"
            ---

            # 月报：把一个月的工作整理成月报

            只读记工里已经确认的记录，整理成中文月报草稿；不改账、不出入账建议。

            ## 取数

            每次 Bash 调用先在开头定义 `wl` 函数（安装版有包装脚本；仓库模式没有时回退到 node）：

            %s
            - 本月用 `--preset this_month`，上月用 `--preset last_month`；用户给了起止日期就用 `--preset custom --start YYYY-MM-DD --end YYYY-MM-DD`（结束日不含）。

            ## 怎么写

            - 建议分节：**本月完成 / 在推进 / 受阻或风险 / 未计入但值得说明 / 下月重点（用户没提就不写）**。
            - 完成率写成“完成率 X%%（完成 A 项 ÷ 计入 B 项）”；被 `excluded` 排除的事项不要算进完成率。
            %s
            """.formatted(
            CLI_HELPER.formatted("wl report-preview --preset this_month"),
            COMMON_RULES);
}
