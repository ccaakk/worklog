package com.worklog;

import com.worklog.config.WorklogProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(WorklogProperties.class)
public class WorklogApplication {
    public static void main(String[] args) {
        SpringApplication.run(WorklogApplication.class, args);
    }
}
