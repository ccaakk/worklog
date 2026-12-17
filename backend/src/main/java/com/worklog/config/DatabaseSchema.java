package com.worklog.config;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class DatabaseSchema {
    private final JdbcTemplate jdbc;

    public DatabaseSchema(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final List<String> TABLES = List.of(
            """
            CREATE TABLE IF NOT EXISTS notes (
              id VARCHAR(64) PRIMARY KEY,
              raw_text LONGTEXT NOT NULL,
              captured_at VARCHAR(32) NOT NULL,
              captured_on CHAR(10) NOT NULL,
              client_request_id VARCHAR(200) NULL,
              UNIQUE KEY idx_notes_request (client_request_id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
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
              UNIQUE KEY uq_proposals_note_attempt (note_id, attempt),
              CONSTRAINT fk_proposals_note FOREIGN KEY (note_id) REFERENCES notes(id),
              CONSTRAINT chk_proposals_status CHECK (status IN ('organizing','pending','applied','partially_applied','discarded','failed'))
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
            """,
            """
            CREATE TABLE IF NOT EXISTS proposal_changes (
              id VARCHAR(64) PRIMARY KEY,
              proposal_id VARCHAR(64) NOT NULL,
              `position` INT NOT NULL,
              change_json LONGTEXT NOT NULL,
              decision VARCHAR(16) NULL,
              KEY idx_changes_proposal (proposal_id, `position`),
              CONSTRAINT fk_changes_proposal FOREIGN KEY (proposal_id) REFERENCES proposals(id) ON DELETE CASCADE,
              CONSTRAINT chk_changes_decision CHECK (decision IS NULL OR decision IN ('accepted','ignored'))
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
            """,
            """
            CREATE TABLE IF NOT EXISTS items (
              id VARCHAR(64) PRIMARY KEY,
              title VARCHAR(500) NOT NULL,
              category VARCHAR(200) NULL,
              status VARCHAR(24) NOT NULL,
              progress INT NULL,
              progress_basis VARCHAR(32) NULL,
              created_at VARCHAR(32) NOT NULL,
              updated_at VARCHAR(32) NOT NULL,
              merged_into VARCHAR(64) NULL,
              KEY idx_items_merged (merged_into),
              CONSTRAINT fk_items_merged FOREIGN KEY (merged_into) REFERENCES items(id),
              CONSTRAINT chk_items_status CHECK (status IN ('planned','in_progress','blocked','done','dropped')),
              CONSTRAINT chk_items_progress CHECK (progress IS NULL OR (progress >= 0 AND progress <= 100)),
              CONSTRAINT chk_items_basis CHECK (progress_basis IS NULL OR progress_basis IN ('stated','confirmed_estimate'))
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
            """,
            """
            CREATE TABLE IF NOT EXISTS item_events (
              id BIGINT AUTO_INCREMENT PRIMARY KEY,
              item_id VARCHAR(64) NOT NULL,
              occurred_on CHAR(10) NOT NULL,
              recorded_at VARCHAR(32) NOT NULL,
              kind VARCHAR(16) NOT NULL,
              activity TINYINT NOT NULL,
              patch_json LONGTEXT NOT NULL,
              before_json LONGTEXT NULL,
              summary VARCHAR(1000) NOT NULL,
              evidence VARCHAR(2000) NULL,
              note_id VARCHAR(64) NULL,
              proposal_id VARCHAR(64) NULL,
              actor VARCHAR(16) NOT NULL,
              KEY idx_events_item_date (item_id, occurred_on, recorded_at, id),
              KEY idx_events_date (occurred_on),
              CONSTRAINT fk_events_item FOREIGN KEY (item_id) REFERENCES items(id),
              CONSTRAINT chk_events_kind CHECK (kind IN ('create','update','merge')),
              CONSTRAINT chk_events_activity CHECK (activity IN (0,1)),
              CONSTRAINT chk_events_actor CHECK (actor IN ('agent','manual','system'))
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
            """,
            """
            CREATE TABLE IF NOT EXISTS item_aliases (
              alias_id VARCHAR(64) PRIMARY KEY,
              item_id VARCHAR(64) NOT NULL,
              KEY idx_aliases_item (item_id),
              CONSTRAINT fk_aliases_alias FOREIGN KEY (alias_id) REFERENCES items(id),
              CONSTRAINT fk_aliases_item FOREIGN KEY (item_id) REFERENCES items(id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
            """,
            """
            CREATE TABLE IF NOT EXISTS item_names (
              id BIGINT AUTO_INCREMENT PRIMARY KEY,
              item_id VARCHAR(64) NOT NULL,
              name VARCHAR(500) NOT NULL,
              normalized_name VARCHAR(500) NOT NULL,
              source VARCHAR(16) NOT NULL,
              created_at VARCHAR(32) NOT NULL,
              UNIQUE KEY uq_names_item_norm (item_id, normalized_name),
              KEY idx_names_norm (normalized_name),
              CONSTRAINT fk_names_item FOREIGN KEY (item_id) REFERENCES items(id),
              CONSTRAINT chk_names_source CHECK (source IN ('create','rename','merge','backfill'))
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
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
              payload_json LONGTEXT NOT NULL,
              markdown LONGTEXT NOT NULL,
              file_path VARCHAR(500) NOT NULL,
              UNIQUE KEY uq_reports_period_version (kind, period_start, period_end, version),
              CONSTRAINT chk_reports_kind CHECK (kind IN ('weekly','monthly','custom'))
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
            """
    );

    @PostConstruct
    public void ensureSchema() {
        for (String ddl : TABLES) {
            jdbc.execute(ddl);
        }
        // Additive upgrades for databases created by an older backend.
        ensureColumn("notes", "client_request_id", "VARCHAR(200) NULL");
        ensureColumn("proposals", "proposed_by", "VARCHAR(32) NOT NULL DEFAULT 'embedded'");
        ensureColumn("proposals", "confirmed_via", "VARCHAR(32) NULL");
        ensureUniqueIndex("notes", "idx_notes_request", "client_request_id");
        jdbc.update(
                "UPDATE proposals SET status = 'failed', error = COALESCE(error, '上次整理被中断，可用 /worklog 重新整理') WHERE status = 'organizing'"
        );
    }

    private void ensureColumn(String table, String column, String definition) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                Integer.class, table, column
        );
        if (count == null || count == 0) {
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private void ensureUniqueIndex(String table, String index, String column) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?",
                Integer.class, table, index
        );
        if (count == null || count == 0) {
            jdbc.execute("CREATE UNIQUE INDEX " + index + " ON " + table + " (" + column + ")");
        }
    }
}
