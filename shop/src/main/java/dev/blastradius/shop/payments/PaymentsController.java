package dev.blastradius.shop.payments;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The payment provider: approves charges after a short, realistic processing delay. */
@RestController
@Profile("payments")
public class PaymentsController {

    public record Charge(String orderRef, int amountCents) {
    }

    @PostMapping("/payments/charge")
    public Map<String, Object> charge(@RequestBody Charge charge) throws InterruptedException {
        Thread.sleep(ThreadLocalRandom.current().nextInt(15, 40));
        return Map.of("paymentId", UUID.randomUUID().toString(), "orderRef", charge.orderRef(), "status", "approved");
    }
}
