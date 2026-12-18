package com.worklog.config;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Component
public class DatabaseSchema {
    private final JdbcTemplate jdbc;
    private final WorklogProperties properties;

    public DatabaseSchema(JdbcTemplate jdbc, WorklogProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    private static final List<String> TABLES = List.of(
            """
            CREATE TABLE IF NOT EXISTS notes (
              id VARCHAR(64) PRIMARY KEY,
              raw_text TEXT NOT NULL,
              captured_at VARCHAR(32) NOT NULL,
              captured_on CHAR(10) NOT NULL,
              client_request_id VARCHAR(200) NULL,
              ignored_at VARCHAR(32) NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS proposals (
              id VARCHAR(64) PRIMARY KEY,
              note_id VARCHAR(64) NOT NULL,
              attempt INT NOT NULL,
              status VARCHAR(24) NOT NULL,
              summary VARCHAR(1000) NULL,
              error VARCHAR(1000) NULL,
              model VARCHAR(120) NULL,
              proposed_by VARCHAR(32) NOT NULL DEFAULT 'claude-code',
              confirmed_via VARCHAR(32) NULL,
              created_at VARCHAR(32) NOT NULL,
              decided_at VARCHAR(32) NULL,
              UNIQUE (note_id, attempt),
              CONSTRAINT fk_proposals_note FOREIGN KEY (note_id) REFERENCES notes(id),
              CONSTRAINT chk_proposals_status CHECK (status IN ('organizing','pending','applied','partially_applied','discarded','failed'))
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS proposal_changes (
              id VARCHAR(64) PRIMARY KEY,
              proposal_id VARCHAR(64) NOT NULL,
              `position` INT NOT NULL,
              change_json TEXT NOT NULL,
              decision VARCHAR(16) NULL,
              CONSTRAINT fk_changes_proposal FOREIGN KEY (proposal_id) REFERENCES proposals(id) ON DELETE CASCADE,
              CONSTRAINT chk_changes_decision CHECK (decision IS NULL OR decision IN ('accepted','ignored'))
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS items (
              id VARCHAR(64) PRIMARY KEY,
              title VARCHAR(500) NOT NULL,
              category VARCHAR(200) NULL,
              detail TEXT NULL,
              status VARCHAR(24) NOT NULL,
              progress INT NULL,
              progress_basis VARCHAR(32) NULL,
              created_at VARCHAR(32) NOT NULL,
              updated_at VARCHAR(32) NOT NULL,
              merged_into VARCHAR(64) NULL,
              CONSTRAINT fk_items_merged FOREIGN KEY (merged_into) REFERENCES items(id),
              CONSTRAINT chk_items_status CHECK (status IN ('planned','in_progress','blocked','done','dropped')),
              CONSTRAINT chk_items_progress CHECK (progress IS NULL OR (progress >= 0 AND progress <= 100)),
              CONSTRAINT chk_items_basis CHECK (progress_basis IS NULL OR progress_basis IN ('stated','confirmed_estimate'))
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS item_events (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              item_id VARCHAR(64) NOT NULL,
              occurred_on CHAR(10) NOT NULL,
              recorded_at VARCHAR(32) NOT NULL,
              kind VARCHAR(16) NOT NULL,
              activity INTEGER NOT NULL,
              patch_json TEXT NOT NULL,
              before_json TEXT NULL,
              summary VARCHAR(1000) NOT NULL,
              evidence VARCHAR(2000) NULL,
              note_id VARCHAR(64) NULL,
              proposal_id VARCHAR(64) NULL,
              actor VARCHAR(16) NOT NULL,
              CONSTRAINT fk_events_item FOREIGN KEY (item_id) REFERENCES items(id),
              CONSTRAINT chk_events_kind CHECK (kind IN ('create','update','merge')),
              CONSTRAINT chk_events_activity CHECK (activity IN (0,1)),
              CONSTRAINT chk_events_actor CHECK (actor IN ('agent','manual','system'))
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS item_aliases (
              alias_id VARCHAR(64) PRIMARY KEY,
              item_id VARCHAR(64) NOT NULL,
              CONSTRAINT fk_aliases_alias FOREIGN KEY (alias_id) REFERENCES items(id),
              CONSTRAINT fk_aliases_item FOREIGN KEY (item_id) REFERENCES items(id)
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS item_names (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              item_id VARCHAR(64) NOT NULL,
              name VARCHAR(500) NOT NULL,
              normalized_name VARCHAR(500) NOT NULL,
              source VARCHAR(16) NOT NULL,
              created_at VARCHAR(32) NOT NULL,
              UNIQUE (item_id, normalized_name),
              CONSTRAINT fk_names_item FOREIGN KEY (item_id) REFERENCES items(id),
              CONSTRAINT chk_names_source CHECK (source IN ('create','rename','merge','backfill'))
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS reports (
              id VARCHAR(64) PRIMARY KEY,
              kind VARCHAR(16) NOT NULL,
              period_start CHAR(10) NOT NULL,
              period_end CHAR(10) NOT NULL,
              version INT NOT NULL,
              generated_at VARCHAR(32) NOT NULL,
              finalized_at VARCHAR(32) NOT NULL,
              fingerprint CHAR(64) NOT NULL,
              payload_json TEXT NOT NULL,
              markdown TEXT NOT NULL,
              file_path VARCHAR(500) NOT NULL,
              UNIQUE (kind, period_start, period_end, version),
              CONSTRAINT chk_reports_kind CHECK (kind IN ('weekly','monthly','custom'))
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS reminders (
              id VARCHAR(64) PRIMARY KEY,
              text VARCHAR(500) NOT NULL,
              remind_at VARCHAR(32) NOT NULL,
              repeat_kind VARCHAR(16) NOT NULL DEFAULT 'none',
              repeat_weekday INTEGER NULL,
              repeat_day INTEGER NULL,
              time_of_day VARCHAR(5) NOT NULL,
              status VARCHAR(16) NOT NULL DEFAULT 'pending',
              fired_for_at VARCHAR(32) NULL,
              fired_at VARCHAR(32) NULL,
              acknowledged_at VARCHAR(32) NULL,
              snooze_until VARCHAR(32) NULL,
              created_at VARCHAR(32) NOT NULL,
              updated_at VARCHAR(32) NOT NULL,
              source VARCHAR(16) NOT NULL DEFAULT 'web',
              CONSTRAINT chk_reminders_repeat CHECK (repeat_kind IN ('none','daily','weekly','monthly')),
              CONSTRAINT chk_reminders_status CHECK (status IN ('pending','done','cancelled')),
              CONSTRAINT chk_reminders_source CHECK (source IN ('web','agent')),
              CONSTRAINT chk_reminders_weekday CHECK (repeat_weekday IS NULL OR repeat_weekday BETWEEN 1 AND 7),
              CONSTRAINT chk_reminders_day CHECK (repeat_day IS NULL OR repeat_day BETWEEN 1 AND 31)
            )
            """
    );

    private static final List<String> INDEXES = List.of(
            "CREATE INDEX IF NOT EXISTS idx_changes_proposal ON proposal_changes (proposal_id, `position`)",
            "CREATE INDEX IF NOT EXISTS idx_items_merged ON items (merged_into)",
            "CREATE INDEX IF NOT EXISTS idx_events_item_date ON item_events (item_id, occurred_on, recorded_at, id)",
            "CREATE INDEX IF NOT EXISTS idx_events_date ON item_events (occurred_on)",
            "CREATE INDEX IF NOT EXISTS idx_aliases_item ON item_aliases (item_id)",
            "CREATE INDEX IF NOT EXISTS idx_names_norm ON item_names (normalized_name)",
            "CREATE INDEX IF NOT EXISTS idx_proposals_status ON proposals (status)",
            "CREATE INDEX IF NOT EXISTS idx_reminders_pending ON reminders (status, remind_at)"
    );

    // Full-text index over notes.raw_text (external-content FTS5, trigram tokenizer handles CJK substrings).
    private static final List<String> FTS_DDL = List.of(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS notes_fts USING fts5(
              raw_text, content='notes', content_rowid='rowid', tokenize='trigram'
            )
            """,
            """
            CREATE TRIGGER IF NOT EXISTS notes_ai AFTER INSERT ON notes BEGIN
              INSERT INTO notes_fts(rowid, raw_text) VALUES (new.rowid, new.raw_text);
            END
            """,
            """
            CREATE TRIGGER IF NOT EXISTS notes_ad AFTER DELETE ON notes BEGIN
              INSERT INTO notes_fts(notes_fts, rowid, raw_text) VALUES ('delete', old.rowid, old.raw_text);
            END
            """,
            """
            CREATE TRIGGER IF NOT EXISTS notes_au AFTER UPDATE ON notes BEGIN
              INSERT INTO notes_fts(notes_fts, rowid, raw_text) VALUES ('delete', old.rowid, old.raw_text);
              INSERT INTO notes_fts(rowid, raw_text) VALUES (new.rowid, new.raw_text);
            END
            """
    );

    @PostConstruct
    public void ensureSchema() {
        Path dbFile = properties.dbFilePath();
        if (dbFile.getParent() != null) {
            try {
                Files.createDirectories(dbFile.getParent());
            } catch (IOException ex) {
                throw new IllegalStateException("无法创建数据目录：" + dbFile.getParent(), ex);
            }
        }
        for (String ddl : TABLES) {
            jdbc.execute(ddl);
        }
        for (String ddl : INDEXES) {
            jdbc.execute(ddl);
        }
        // Additive upgrades for databases created by an older backend.
        ensureColumn("notes", "client_request_id", "VARCHAR(200) NULL");
        ensureColumn("notes", "ignored_at", "VARCHAR(32) NULL");
        ensureColumn("items", "detail", "TEXT NULL");
        ensureColumn("proposals", "proposed_by", "VARCHAR(32) NOT NULL DEFAULT 'embedded'");
        ensureColumn("proposals", "confirmed_via", "VARCHAR(32) NULL");
        ensureUniqueIndex("notes", "idx_notes_request", "client_request_id");
        jdbc.update(
                "UPDATE proposals SET status = 'failed', error = COALESCE(error, '上次整理被中断，可用 /worklog 重新整理') WHERE status = 'organizing'"
        );
        for (String ddl : FTS_DDL) {
            jdbc.execute(ddl);
        }
        // Triggers keep the index current at runtime; rebuild once at startup so older databases are indexed too.
        jdbc.execute("INSERT INTO notes_fts(notes_fts) VALUES ('rebuild')");
    }

    private void ensureColumn(String table, String column, String definition) {
        List<String> columns = jdbc.query(
                "PRAGMA table_info(" + table + ")",
                (rs, rowNum) -> rs.getString("name")
        );
        if (!columns.contains(column)) {
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private void ensureUniqueIndex(String table, String index, String column) {
        List<String> indexes = jdbc.query(
                "PRAGMA index_list(" + table + ")",
                (rs, rowNum) -> rs.getString("name")
        );
        if (!indexes.contains(index)) {
            jdbc.execute("CREATE UNIQUE INDEX " + index + " ON " + table + " (" + column + ")");
        }
    }
}
