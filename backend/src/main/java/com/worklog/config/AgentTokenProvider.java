package com.worklog.config;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.HexFormat;

@Component
public class AgentTokenProvider {
    private final Path tokenPath;
    private String token;

    public AgentTokenProvider(WorklogProperties properties) {
        this.tokenPath = properties.tokenFilePath();
    }

    @PostConstruct
    public void initialize() {
        try {
            if (Files.exists(tokenPath)) {
                String existing = Files.readString(tokenPath, StandardCharsets.UTF_8).trim();
                if (existing.length() >= 32) {
                    token = existing;
                    return;
                }
            }
            byte[] bytes = new byte[24];
            new SecureRandom().nextBytes(bytes);
            token = HexFormat.of().formatHex(bytes);
            Path parent = tokenPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(tokenPath, token + System.lineSeparator(), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(tokenPath, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Windows: best effort only. The token is still confined to the local data directory.
            }
        } catch (IOException ex) {
            throw new IllegalStateException("无法读取或生成代理 token: " + tokenPath, ex);
        }
    }

    public String token() {
        return token;
    }

    public Path tokenPath() {
        return tokenPath;
    }
}
