package com.worklog;

import com.worklog.config.DatabaseSchema;
import com.worklog.config.WorklogProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaUpgradeTest {
    private static final String MATCH_SQL =
            "SELECT COUNT(*) FROM notes_fts JOIN notes n ON n.rowid = notes_fts.rowid WHERE notes_fts MATCH ?";

    @Test
    void upgradesOldNotesTableAndBuildsFtsIndex(@TempDir Path dir) {
        Path db = dir.resolve("old.db");
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + db));
        jdbc.execute(
                """
                CREATE TABLE notes (
                  id VARCHAR(64) PRIMARY KEY,
                  raw_text TEXT NOT NULL,
                  captured_at VARCHAR(32) NOT NULL,
                  captured_on CHAR(10) NOT NULL
                )
                """
        );
        jdbc.update("INSERT INTO notes (id, raw_text, captured_at, captured_on) VALUES ('n1', '旧版本里记的支付回调联调', '2026-12-17T10:00:00.000Z', '2026-12-17')");

        WorklogProperties props = new WorklogProperties();
        props.setDbPath(db.toString());
        new DatabaseSchema(jdbc, props).ensureSchema();

        assertTrue(jdbc.query("PRAGMA table_info(notes)", (rs, rowNum) -> rs.getString("name"))
                .contains("ignored_at"));
        assertEquals(1, jdbc.queryForObject(MATCH_SQL, Integer.class, "\"支付回调\""));

        // Triggers keep the index in sync after the upgrade.
        jdbc.update("INSERT INTO notes (id, raw_text, captured_at, captured_on) VALUES ('n2', '新来的支付回调记录', '2026-12-18T01:00:00.000Z', '2026-12-18')");
        assertEquals(2, jdbc.queryForObject(MATCH_SQL, Integer.class, "\"支付回调\""));
    }

    @Test
    void upgradesOldDatabaseWithRemindersTable(@TempDir Path dir) {
        Path db = dir.resolve("old-reminders.db");
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + db));
        jdbc.execute(
                """
                CREATE TABLE notes (
                  id VARCHAR(64) PRIMARY KEY,
                  raw_text TEXT NOT NULL,
                  captured_at VARCHAR(32) NOT NULL,
                  captured_on CHAR(10) NOT NULL
                )
                """
        );

        WorklogProperties props = new WorklogProperties();
        props.setDbPath(db.toString());
        new DatabaseSchema(jdbc, props).ensureSchema();

        assertTrue(jdbc.query("PRAGMA table_info(reminders)", (rs, rowNum) -> rs.getString("name"))
                .contains("snooze_until"));
        jdbc.update(
                "INSERT INTO reminders (id, text, remind_at, repeat_kind, time_of_day, status, created_at, updated_at, source) "
                        + "VALUES ('r1', '旧库升级后的提醒', '2026-12-19T07:00:00.000Z', 'none', '15:00', 'pending', "
                        + "'2026-12-18T10:00:00.000Z', '2026-12-18T10:00:00.000Z', 'web')"
        );
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM reminders", Integer.class));
    }
}
