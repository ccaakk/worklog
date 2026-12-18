package com.worklog;

import com.worklog.config.WorklogProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(WorklogProperties.class)
public class WorklogApplication {
    public static void main(String[] args) {
        // Reminder tray balloons need non-headless AWT. Spring Boot sets java.awt.headless=true early and only
        // binds spring.main.headless afterwards, so set the system property before it starts.
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "false");
        }
        SpringApplication.run(WorklogApplication.class, args);
    }
}
