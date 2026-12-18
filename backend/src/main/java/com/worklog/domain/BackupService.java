package com.worklog.domain;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.worklog.config.WorklogProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSetMetaData;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

@Service
public class BackupService {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private static final List<String[]> TABLES = List.of(
            new String[]{"notes", "captured_at, id"},
            new String[]{"proposals", "note_id, attempt"},
            new String[]{"proposal_changes", "proposal_id, `position`"},
            new String[]{"items", "id"},
            new String[]{"item_names", "id"},
            new String[]{"item_events", "id"},
            new String[]{"item_aliases", "alias_id"},
            new String[]{"reports", "id"},
            new String[]{"reminders", "id"}
    );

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

    /** Temporary database snapshot on disk; the caller streams it and then deletes it. */
    public record Snapshot(String filename, Path path, long size) {
    }

    public String jsonFilename() {
        return "worklog-export-" + STAMP.format(Instant.now()) + ".json";
    }

    /** Streams the full export as JSON so large ledgers never sit in heap as one object tree. */
    public void writeJson(OutputStream out) {
        JsonGenerator gen = null;
        try {
            gen = json.getFactory().createGenerator(out);
            gen.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
            gen.writeStartObject();
            gen.writeStringField("app", "worklog-agent");
            gen.writeStringField("exported_at", time.nowIso());
            gen.writeNumberField("schema_version", 1);
            JsonGenerator writer = gen;
            for (String[] table : TABLES) {
                writer.writeFieldName(table[0]);
                writer.writeStartArray();
                jdbc.query("SELECT * FROM " + table[0] + " ORDER BY " + table[1], rs -> {
                    ResultSetMetaData meta = rs.getMetaData();
                    try {
                        writer.writeStartObject();
                        for (int i = 1; i <= meta.getColumnCount(); i++) {
                            writer.writeFieldName(meta.getColumnLabel(i));
                            Object value = rs.getObject(i);
                            if (value == null) {
                                writer.writeNull();
                            } else {
                                writer.writeObject(value);
                            }
                        }
                        writer.writeEndObject();
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                });
                writer.writeEndArray();
            }
            writer.writeEndObject();
            writer.flush();
        } catch (IOException ex) {
            throw new IllegalStateException("无法生成 JSON 导出", ex);
        } catch (UncheckedIOException ex) {
            throw new IllegalStateException("无法生成 JSON 导出", ex.getCause());
        } finally {
            if (gen != null) {
                try {
                    gen.close();
                } catch (IOException ignored) {
                    // Closing the generator must not mask an earlier failure.
                }
            }
        }
    }

    public Snapshot dumpDatabase() {
        Path workDir = properties.backupDirPath();
        Path output = null;
        try {
            Files.createDirectories(workDir);
            String nonce = UUID.randomUUID().toString();
            output = workDir.resolve(".backup-" + nonce + ".sqlite");
            String target = output.toAbsolutePath().toString().replace("'", "''");
            jdbc.execute("VACUUM INTO '" + target + "'");
            long size = Files.size(output);
            return new Snapshot("worklog-" + STAMP.format(Instant.now()) + ".sqlite", output, size);
        } catch (Exception ex) {
            deleteQuietly(output);
            throw new IllegalStateException("数据库备份失败：" + ex.getMessage(), ex);
        }
    }

    public static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // Temporary backup files are best-effort cleanup.
        }
    }
}
