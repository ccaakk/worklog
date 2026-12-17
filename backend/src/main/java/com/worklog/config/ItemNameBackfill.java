package com.worklog.config;

import com.worklog.domain.LedgerService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Rebuilds missing item names on every start; safe to rerun after restoring an old backup. */
@Component
public class ItemNameBackfill implements ApplicationRunner {
    private final LedgerService ledger;

    public ItemNameBackfill(LedgerService ledger) {
        this.ledger = ledger;
    }

    @Override
    public void run(ApplicationArguments args) {
        ledger.backfillItemNames();
    }
}
