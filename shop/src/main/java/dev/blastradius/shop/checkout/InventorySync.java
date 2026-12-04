package dev.blastradius.shop.checkout;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.blastradius.shop.ops.OpsConfig;

/**
 * A background job that, when the noise switch is on, logs alarming but harmless errors
 * about retired SKUs. It powers the red-herring scenario: loud logs, healthy customers.
 */
@Component
@Profile("checkout")
class InventorySync {

    private static final Logger log = LoggerFactory.getLogger(InventorySync.class);
    private final OpsConfig config;
    private int run;

    InventorySync(OpsConfig config) {
        this.config = config;
    }

    @Scheduled(fixedRate = 3000)
    void sync() {
        if (config.getBool("noise.inventory-sync-errors")) {
            run++;
            log.error("inventory-sync: catalog returned 404 for retired SKU legacy-{} (batch {})", 1000 + run % 37, run);
        }
    }
}
