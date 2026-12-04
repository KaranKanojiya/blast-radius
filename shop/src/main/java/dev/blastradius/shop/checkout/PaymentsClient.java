package dev.blastradius.shop.checkout;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import dev.blastradius.shop.ops.OpsConfig;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Calls the payments service. Timeout, retries and the circuit breaker are read from
 * {@link OpsConfig} on every call, so a GameDay fix takes effect immediately.
 */
@Component
@Profile("checkout")
class PaymentsClient {

    static final class PaymentsUnavailable extends RuntimeException {
        final String outcome;

        PaymentsUnavailable(String outcome, String message, Throwable cause) {
            super(message, cause);
            this.outcome = outcome;
        }
    }

    private static final Logger log = LoggerFactory.getLogger(PaymentsClient.class);
    private static final long SLOW_CALL_MS = 1000;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final URI chargeUri;
    private final OpsConfig config;
    private final MeterRegistry meters;
    private final CircuitBreaker breaker = new CircuitBreaker(5, Duration.ofSeconds(10), Clock.systemUTC());

    PaymentsClient(@Value("${shop.payments-url}") String paymentsUrl, OpsConfig config, MeterRegistry meters) {
        this.chargeUri = URI.create(paymentsUrl + "/payments/charge");
        this.config = config;
        this.meters = meters;
    }

    void charge(String orderRef, int amountCents) {
        boolean breakerOn = config.getBool("payments.circuit-breaker.enabled");
        if (breakerOn && !breaker.allowRequest()) {
            record("short_circuit", 0);
            throw new PaymentsUnavailable("short_circuit", "payments circuit breaker is open", null);
        }
        int attempts = 1 + config.getInt("payments.retries");
        PaymentsUnavailable last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                callOnce(orderRef, amountCents);
                if (breakerOn) {
                    breaker.onSuccess();
                }
                return;
            } catch (PaymentsUnavailable e) {
                last = e;
                if (attempt < attempts) {
                    sleep(100L << (attempt - 1));
                }
            }
        }
        if (breakerOn) {
            breaker.onFailure();
        }
        throw last;
    }

    private void callOnce(String orderRef, int amountCents) {
        int timeoutMs = config.getInt("payments.timeout-ms");
        HttpRequest request = HttpRequest.newBuilder(chargeUri)
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"orderRef\":\"" + orderRef + "\",\"amountCents\":" + amountCents + "}"))
                .build();
        long start = System.nanoTime();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (response.statusCode() != 200) {
                record("error", ms);
                log.warn("Payments returned HTTP {} for order {}", response.statusCode(), orderRef);
                throw new PaymentsUnavailable("error", "payments returned HTTP " + response.statusCode(), null);
            }
            record("ok", ms);
            if (ms > SLOW_CALL_MS) {
                log.warn("Slow payments call: {} ms for order {}", ms, orderRef);
            }
        } catch (HttpTimeoutException e) {
            record("timeout", timeoutMs);
            log.warn("Payments call timed out after {} ms for order {}", timeoutMs, orderRef);
            throw new PaymentsUnavailable("timeout", "payments timed out after " + timeoutMs + " ms", e);
        } catch (IOException e) {
            record("error", (System.nanoTime() - start) / 1_000_000);
            log.warn("Payments call failed for order {}: {}", orderRef, e.toString());
            throw new PaymentsUnavailable("error", "payments call failed: " + e.getClass().getSimpleName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PaymentsUnavailable("error", "interrupted", e);
        }
    }

    CircuitBreaker.State breakerState() {
        return breaker.state();
    }

    void resetBreaker() {
        breaker.reset();
    }

    private void record(String outcome, long ms) {
        Timer.builder("payments_client").tag("outcome", outcome).publishPercentileHistogram().register(meters)
                .record(Duration.ofMillis(ms));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
