package com.worklog.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.worklog.config.WorklogProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSetMetaData;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class BackupService {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final WorklogProperties properties;
    private final TimeService time;

    public BackupService(JdbcTemplate jdbc, ObjectMapper json, WorklogProperties properties, TimeService time) {
        this.jdbc = jdbc;
        this.json = json;
        this.properties = properties;
        this.time = time;
    }

    public record BackupFile(String filename, byte[] data, String contentType) {
    }

    public BackupFile exportJson() {
        List<String[]> tables = List.of(
                new String[]{"notes", "captured_at, id"},
                new String[]{"proposals", "note_id, attempt"},
                new String[]{"proposal_changes", "proposal_id, `position`"},
                new String[]{"items", "id"},
                new String[]{"item_names", "id"},
                new String[]{"item_events", "id"},
                new String[]{"item_aliases", "alias_id"},
                new String[]{"reports", "id"}
        );
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("app", "worklog-agent");
        data.put("exported_at", time.nowIso());
        data.put("schema_version", 1);
        for (String[] table : tables) {
            data.put(table[0], jdbc.query(
                    "SELECT * FROM " + table[0] + " ORDER BY " + table[1],
                    (rs, rowNum) -> {
                        ResultSetMetaData meta = rs.getMetaData();
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 1; i <= meta.getColumnCount(); i++) {
                            row.put(meta.getColumnLabel(i), rs.getObject(i));
                        }
                        return row;
                    }
            ));
        }
        try {
            byte[] bytes = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(data);
            return new BackupFile("worklog-export-" + STAMP.format(Instant.now()) + ".json", bytes, "application/json");
        } catch (Exception ex) {
            throw new IllegalStateException("无法生成 JSON 导出", ex);
        }
    }

    public BackupFile dumpDatabase() {
        Path workDir = properties.backupDirPath();
        Path defaults = null;
        Path output = null;
        Path errors = null;
        try {
            Files.createDirectories(workDir);
            String nonce = UUID.randomUUID().toString();
            defaults = workDir.resolve(".mysqldump-" + nonce + ".cnf");
            output = workDir.resolve(".mysqldump-" + nonce + ".sql");
            errors = workDir.resolve(".mysqldump-" + nonce + ".err");
            String config = "[client]\n"
                    + "user=" + properties.getDbUser() + "\n"
                    + "password=" + properties.getDbPassword() + "\n"
                    + "host=" + properties.getDbHost() + "\n"
                    + "port=" + properties.getDbPort() + "\n"
                    + "default-character-set=utf8mb4\n";
            Files.writeString(defaults, config, StandardCharsets.UTF_8);

            List<String> command = new ArrayList<>();
            command.add(properties.getMysqldumpPath());
            command.add("--defaults-extra-file=" + defaults.toAbsolutePath());
            command.add("--single-transaction");
            command.add("--skip-lock-tables");
            command.add("--no-tablespaces");
            command.add("--default-character-set=utf8mb4");
            command.add("--databases");
            command.add(properties.getDbName());

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectOutput(output.toFile());
            builder.redirectError(errors.toFile());
            Process process = builder.start();
            int exit = process.waitFor();
            if (exit != 0) {
                String stderr = Files.exists(errors) ? Files.readString(errors, StandardCharsets.UTF_8) : "";
                String message = stderr.trim();
                if (message.length() > 500) {
                    message = message.substring(0, 500);
                }
                throw new IllegalStateException("数据库备份失败：" + (message.isEmpty() ? "mysqldump 退出码 " + exit : message));
            }
            byte[] data = Files.readAllBytes(output);
            return new BackupFile("worklog-" + STAMP.format(Instant.now()) + ".sql", data, "application/sql");
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("数据库备份失败：" + ex.getMessage(), ex);
        } finally {
            deleteQuietly(defaults);
            deleteQuietly(output);
            deleteQuietly(errors);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // Temporary dump files are best-effort cleanup.
        }
    }
}
