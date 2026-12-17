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
              client_request_id VARCHAR(200) NULL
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
            """
    );

    private static final List<String> INDEXES = List.of(
            "CREATE INDEX IF NOT EXISTS idx_changes_proposal ON proposal_changes (proposal_id, `position`)",
            "CREATE INDEX IF NOT EXISTS idx_items_merged ON items (merged_into)",
            "CREATE INDEX IF NOT EXISTS idx_events_item_date ON item_events (item_id, occurred_on, recorded_at, id)",
            "CREATE INDEX IF NOT EXISTS idx_events_date ON item_events (occurred_on)",
            "CREATE INDEX IF NOT EXISTS idx_aliases_item ON item_aliases (item_id)",
            "CREATE INDEX IF NOT EXISTS idx_names_norm ON item_names (normalized_name)",
            "CREATE INDEX IF NOT EXISTS idx_proposals_status ON proposals (status)"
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
        ensureColumn("items", "detail", "TEXT NULL");
        ensureColumn("proposals", "proposed_by", "VARCHAR(32) NOT NULL DEFAULT 'embedded'");
        ensureColumn("proposals", "confirmed_via", "VARCHAR(32) NULL");
        ensureUniqueIndex("notes", "idx_notes_request", "client_request_id");
        jdbc.update(
                "UPDATE proposals SET status = 'failed', error = COALESCE(error, '上次整理被中断，可用 /worklog 重新整理') WHERE status = 'organizing'"
        );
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
