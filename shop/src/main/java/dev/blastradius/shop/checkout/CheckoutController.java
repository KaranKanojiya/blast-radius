package dev.blastradius.shop.checkout;

import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import dev.blastradius.shop.ops.OpsConfig;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Takes an order: prices it, charges payments, stores it. With the circuit breaker enabled,
 * a payments failure stores the order as "pending" instead of failing the customer.
 */
@RestController
@Profile("checkout")
class CheckoutController {

    record Order(String sku, int qty, int unitPriceCents) {
    }

    private static final Logger log = LoggerFactory.getLogger(CheckoutController.class);

    private final PaymentsClient payments;
    private final JdbcTemplate db;
    private final OpsConfig config;
    private final MeterRegistry meters;

    CheckoutController(PaymentsClient payments, JdbcTemplate db, OpsConfig config, MeterRegistry meters) {
        this.payments = payments;
        this.db = db;
        this.config = config;
        this.meters = meters;
    }

    @PostMapping("/checkout")
    ResponseEntity<Map<String, Object>> checkout(@RequestBody Order order) {
        String ref = UUID.randomUUID().toString().substring(0, 8);
        int amount = price(order);
        String status = "approved";
        try {
            payments.charge(ref, amount);
        } catch (PaymentsClient.PaymentsUnavailable e) {
            if (!config.getBool("payments.circuit-breaker.enabled")) {
                count("failed");
                throw e;
            }
            status = "pending";
            log.info("Payments unavailable ({}); order {} stored as pending", e.outcome, ref);
        }
        db.update("INSERT INTO orders (ref, sku, qty, amount_cents, status) VALUES (?, ?, ?, ?, ?)",
                ref, order.sku(), order.qty(), amount, status);
        count(status);
        return ResponseEntity.ok(Map.of("orderRef", ref, "status", status, "amountCents", amount));
    }

    private int price(Order order) {
        if (config.getBool("flags.pricing-v2")) {
            Integer discountCents = null; // pricing-v2 reads a discount table that was never populated
            return order.qty() * order.unitPriceCents() - discountCents;
        }
        return order.qty() * order.unitPriceCents();
    }

    private void count(String outcome) {
        meters.counter("checkout_orders", "outcome", outcome).increment();
    }

    @ExceptionHandler(PaymentsClient.PaymentsUnavailable.class)
    ResponseEntity<Map<String, String>> paymentsDown(PaymentsClient.PaymentsUnavailable e) {
        log.error("Checkout failed: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Map<String, String>> databaseDown(DataAccessException e) {
        count("failed");
        log.error("Checkout failed: database error: {}", e.getMostSpecificCause().toString());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "database unavailable"));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<Map<String, String>> bug(RuntimeException e) {
        count("failed");
        log.error("Checkout failed: unexpected error", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", "internal error"));
    }
}
