package dev.blastradius.shop.loadgen;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

/**
 * Steady customer traffic against checkout. Records what customers experience (latency and
 * outcome with a 3 s client timeout), which is the GameDay's steady-state signal.
 */
@Component
@Profile("loadgen")
class LoadGenerator {

    private static final String[] SKUS = {"mug", "tee", "cap", "sticker", "hoodie"};

    private final HttpClient http = HttpClient.newBuilder().executor(Executors.newVirtualThreadPerTaskExecutor())
            .connectTimeout(Duration.ofSeconds(2)).build();
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor();
    private final URI target;
    private final int rps;
    private final MeterRegistry meters;

    LoadGenerator(@Value("${shop.loadgen.target}") String target, @Value("${shop.loadgen.rps:20}") int rps, MeterRegistry meters) {
        this.target = URI.create(target + "/checkout");
        this.rps = rps;
        this.meters = meters;
    }

    @PostConstruct
    void start() {
        ticker.scheduleAtFixedRate(this::fire, 5000, 1000 / rps, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        ticker.shutdownNow();
    }

    private void fire() {
        String sku = SKUS[ThreadLocalRandom.current().nextInt(SKUS.length)];
        String body = "{\"sku\":\"" + sku + "\",\"qty\":" + ThreadLocalRandom.current().nextInt(1, 4) + ",\"unitPriceCents\":1500}";
        HttpRequest request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        long start = System.nanoTime();
        http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((response, error) -> {
            String outcome;
            if (error != null) {
                outcome = error.getCause() instanceof HttpTimeoutException || error instanceof HttpTimeoutException ? "timeout" : "error";
            } else {
                outcome = response.statusCode() == 200 ? "ok" : "error";
            }
            Timer.builder("loadgen_request").tag("outcome", outcome).publishPercentileHistogram().register(meters)
                    .record(Duration.ofNanos(System.nanoTime() - start));
        });
    }
}
