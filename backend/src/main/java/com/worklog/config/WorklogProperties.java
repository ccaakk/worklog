package com.worklog.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "worklog")
public class WorklogProperties {
    private String dataDir = "./data";
    private String reportDir = "./reports";
    private String backupDir = "./data/backups";
    private String tokenFile = "";
    private String timezone = "";
    private String dbPath = "";
    private String skillsDir = "";
    private Skills skills = new Skills();

    public static class Skills {
        private boolean revealEnabled = true;

        public boolean isRevealEnabled() {
            return revealEnabled;
        }

        public void setRevealEnabled(boolean revealEnabled) {
            this.revealEnabled = revealEnabled;
        }
    }

    public Skills getSkills() {
        return skills;
    }

    public void setSkills(Skills skills) {
        this.skills = skills;
    }

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public String getReportDir() {
        return reportDir;
    }

    public void setReportDir(String reportDir) {
        this.reportDir = reportDir;
    }

    public String getBackupDir() {
        return backupDir;
    }

    public void setBackupDir(String backupDir) {
        this.backupDir = backupDir;
    }

    public String getTokenFile() {
        return tokenFile;
    }

    public void setTokenFile(String tokenFile) {
        this.tokenFile = tokenFile;
    }

    public String getTimezone() {
        return timezone;
    }

    public void setTimezone(String timezone) {
        this.timezone = timezone;
    }

    public String getDbPath() {
        return dbPath;
    }

    public void setDbPath(String dbPath) {
        this.dbPath = dbPath;
    }

    public Path dataDirPath() {
        return Path.of(dataDir).toAbsolutePath().normalize();
    }

    public Path reportDirPath() {
        return Path.of(reportDir).toAbsolutePath().normalize();
    }

    public Path backupDirPath() {
        return Path.of(backupDir).toAbsolutePath().normalize();
    }

    public Path tokenFilePath() {
        if (tokenFile != null && !tokenFile.isBlank()) {
            return Path.of(tokenFile).toAbsolutePath().normalize();
        }
        return dataDirPath().resolve("agent-token");
    }

    public Path dbFilePath() {
        if (dbPath != null && !dbPath.isBlank()) {
            return Path.of(dbPath).toAbsolutePath().normalize();
        }
        return dataDirPath().resolve("worklog.db");
    }

    public String getSkillsDir() {
        return skillsDir;
    }

    public void setSkillsDir(String skillsDir) {
        this.skillsDir = skillsDir;
    }

    /** User-level Claude Code skills directory where imported report skills are written. */
    public Path skillsDirPath() {
        if (skillsDir != null && !skillsDir.isBlank()) {
            return Path.of(skillsDir).toAbsolutePath().normalize();
        }
        return Path.of(System.getProperty("user.home"), ".claude", "skills").toAbsolutePath().normalize();
    }

    public String effectiveTimeZone() {
        if (timezone != null && !timezone.isBlank()) {
            return timezone;
        }
        return java.time.ZoneId.systemDefault().getId();
    }
}
