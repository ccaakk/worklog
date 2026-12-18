package com.worklog.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Best-effort "open file location" in the OS file manager. Never throws: unsupported platforms,
 * disabled configuration and launch failures are logged and reported as false so callers can show
 * the path instead.
 */
@Component
public class FileRevealer {
    private static final Logger log = LoggerFactory.getLogger(FileRevealer.class);

    private final WorklogProperties properties;

    public FileRevealer(WorklogProperties properties) {
        this.properties = properties;
    }

    public boolean reveal(Path target) {
        if (target == null || !Files.exists(target)) {
            return false;
        }
        if (!properties.getSkills().isRevealEnabled()) {
            return false;
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) {
            return false;
        }
        try {
            // explorer.exe exits non-zero even on success, so only the spawn itself is checked.
            new ProcessBuilder("explorer.exe", "/select," + target.toAbsolutePath()).start();
            return true;
        } catch (IOException | RuntimeException ex) {
            log.info("Open file location failed for {}: {}", target, ex.toString());
            return false;
        }
    }
}
