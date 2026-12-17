package com.worklog.config;

import com.worklog.domain.LedgerService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Rebuilds missing item names for legacy databases (items present but names table empty). */
@Component
public class ItemNameBackfill implements ApplicationRunner {
    private final LedgerService ledger;

    public ItemNameBackfill(LedgerService ledger) {
        this.ledger = ledger;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (ledger.needsItemNameBackfill()) {
            ledger.backfillItemNames();
        }
    }
}
