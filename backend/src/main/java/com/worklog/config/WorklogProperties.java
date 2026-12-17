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
    private String dbName = "worklog";
    private String dbHost = "127.0.0.1";
    private int dbPort = 3306;
    private String dbUser = "root";
    private String dbPassword = "1234";
    private String mysqldumpPath = "mysqldump";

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

    public String getDbName() {
        return dbName;
    }

    public void setDbName(String dbName) {
        this.dbName = dbName;
    }

    public String getDbHost() {
        return dbHost;
    }

    public void setDbHost(String dbHost) {
        this.dbHost = dbHost;
    }

    public int getDbPort() {
        return dbPort;
    }

    public void setDbPort(int dbPort) {
        this.dbPort = dbPort;
    }

    public String getDbUser() {
        return dbUser;
    }

    public void setDbUser(String dbUser) {
        this.dbUser = dbUser;
    }

    public String getDbPassword() {
        return dbPassword;
    }

    public void setDbPassword(String dbPassword) {
        this.dbPassword = dbPassword;
    }

    public String getMysqldumpPath() {
        return mysqldumpPath;
    }

    public void setMysqldumpPath(String mysqldumpPath) {
        this.mysqldumpPath = mysqldumpPath;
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

    public String effectiveTimeZone() {
        if (timezone != null && !timezone.isBlank()) {
            return timezone;
        }
        return java.time.ZoneId.systemDefault().getId();
    }
}
