package com.worklog.config;

import com.worklog.domain.Models;
import com.worklog.domain.ReminderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** Polls for due reminders and pops a desktop notification for each newly fired occurrence. */
@Component
@ConditionalOnProperty(name = "worklog.reminders.enabled", havingValue = "true", matchIfMissing = true)
public class ReminderScheduler {
    private static final Logger log = LoggerFactory.getLogger(ReminderScheduler.class);

    private final ReminderService reminders;
    private final DesktopNotifier notifier;

    public ReminderScheduler(ReminderService reminders, DesktopNotifier notifier) {
        this.reminders = reminders;
        this.notifier = notifier;
    }

    @Scheduled(fixedDelay = 5000)
    public void tick() {
        try {
            for (Models.ReminderView reminder : reminders.fireDue(Instant.now())) {
                notifier.notify("记工提醒", reminder.text());
            }
        } catch (Exception ex) {
            log.warn("Reminder tick failed: {}", ex.toString());
        }
    }
}
