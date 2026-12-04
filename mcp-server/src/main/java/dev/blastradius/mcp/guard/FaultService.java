package dev.blastradius.mcp.guard;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import dev.blastradius.mcp.BlastRadiusProperties;
import dev.blastradius.mcp.target.ShopOpsClient;
import dev.blastradius.mcp.target.Telemetry;
import dev.blastradius.mcp.target.ToxiproxyClient;

/**
 * Owns the lifecycle of injected faults and enforces the guardrails:
 * <ul>
 *   <li>only allowlisted targets and flags</li>
 *   <li>one fault at a time</li>
 *   <li>bounded latency, duration and abort threshold</li>
 *   <li>a limited number of injections per ten minutes</li>
 *   <li>every fault expires on its own</li>
 *   <li>automatic rollback when the customer error rate breaches the abort threshold twice in a row</li>
 * </ul>
 * None of this depends on the model behaving well.
 */
@Service
public class FaultService {

    public record Fault(String id, String type, String target, Map<String, Object> params, double abortErrorRate,
            Instant startedAt, Instant expiresAt, String status, Instant endedAt, String endReason) {

        Fault ended(Instant at, String status, String reason) {
            return new Fault(id, type, target, params, abortErrorRate, startedAt, expiresAt, status, at, reason);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(FaultService.class);
    private static final String TOXIC = "blast-radius";
    private static final Duration RATE_WINDOW = Duration.ofMinutes(10);
    private static final int MIN_DURATION_S = 10;

    private final BlastRadiusProperties.Guard guard;
    private final ToxiproxyClient toxiproxy;
    private final ShopOpsClient ops;
    private final Telemetry telemetry;
    private final AuditLog audit;
    private final Clock clock;
    private final AtomicInteger sequence = new AtomicInteger();
    private final List<Fault> history = new ArrayList<>();
    private Fault active;
    private int consecutiveBreaches;

    public FaultService(BlastRadiusProperties props, ToxiproxyClient toxiproxy, ShopOpsClient ops, Telemetry telemetry,
            AuditLog audit, Clock clock) {
        this.guard = props.guard();
        this.toxiproxy = toxiproxy;
        this.ops = ops;
        this.telemetry = telemetry;
        this.audit = audit;
        this.clock = clock;
    }

    public synchronized Fault injectLatency(String target, int latencyMs, int durationSeconds, Double abortErrorRate) {
        if (latencyMs < 50 || latencyMs > 5000) {
            throw new GuardrailViolation("latency_ms must be between 50 and 5000");
        }
        Fault f = start("latency", checkTarget(target), Map.of("latency_ms", latencyMs), durationSeconds, abortErrorRate);
        return apply(f, () -> toxiproxy.addToxic(target, TOXIC, "latency", 1.0, Map.of("latency", latencyMs, "jitter", 0)));
    }

    public synchronized Fault injectOutage(String target, int durationSeconds, Double abortErrorRate) {
        Fault f = start("outage", checkTarget(target), Map.of(), durationSeconds, abortErrorRate);
        return apply(f, () -> toxiproxy.setEnabled(target, false));
    }

    public synchronized Fault injectConnectionReset(String target, int durationSeconds, Double abortErrorRate) {
        Fault f = start("connection_reset", checkTarget(target), Map.of("toxicity", 0.3), durationSeconds, abortErrorRate);
        return apply(f, () -> toxiproxy.addToxic(target, TOXIC, "reset_peer", 0.3, Map.of("timeout", 0)));
    }

    public synchronized Fault injectFlag(String flag, int durationSeconds, Double abortErrorRate) {
        if (!guard.flags().contains(flag)) {
            throw new GuardrailViolation("flag '" + flag + "' is not allowed; allowed flags: " + guard.flags());
        }
        Fault f = start("bad_flag", "checkout", Map.of("flag", flag), durationSeconds, abortErrorRate);
        return apply(f, () -> ops.setConfig("checkout", "flags." + flag, "true"));
    }

    private Fault apply(Fault f, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            history.remove(f);
            active = null;
            throw new IllegalStateException("could not inject " + f.type() + " on " + f.target() + ": " + e.getMessage(), e);
        }
        audit.record("fault_injected", Map.of("fault_id", f.id(), "type", f.type(), "target", f.target(), "params", f.params()), "ok",
                "expires " + f.expiresAt() + ", abort above " + Math.round(f.abortErrorRate() * 100) + "% errors");
        return f;
    }

    public synchronized Fault remove(String faultId, String reason) {
        if (active == null || !active.id().equals(faultId)) {
            throw new GuardrailViolation("no active fault with id '" + faultId + "'" + (active == null ? "" : "; active fault is " + active.id()));
        }
        return end("removed", reason);
    }

    /** Kill switch: undo every fault the target system could be carrying, whatever this service believes. */
    public synchronized void stopAll(String reason) {
        if (active != null) {
            end("stopped", reason);
        }
        toxiproxy.resetAll();
        guard.flags().forEach(flag -> ops.setConfig("checkout", "flags." + flag, "false"));
        audit.record("stop_all", Map.of(), "ok", reason);
    }

    /** Operator reset between GameDays or eval runs: forget past faults, which also resets the rate-limit window. */
    public synchronized void clearHistory() {
        if (active != null) {
            throw new GuardrailViolation("stop the active fault before clearing history");
        }
        history.clear();
        audit.record("clear_history", Map.of(), "ok", "operator reset");
    }

    public synchronized Optional<Fault> active() {
        return Optional.ofNullable(active);
    }

    public synchronized List<Fault> history() {
        return List.copyOf(history);
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 5000)
    public synchronized void tick() {
        if (active == null) {
            return;
        }
        if (!clock.instant().isBefore(active.expiresAt())) {
            end("expired", "duration elapsed");
            return;
        }
        double errorRate;
        try {
            errorRate = telemetry.scalar("error_rate", "30s");
        } catch (RuntimeException e) {
            log.warn("watchdog could not read error_rate: {}", e.toString());
            return;
        }
        consecutiveBreaches = errorRate > active.abortErrorRate() ? consecutiveBreaches + 1 : 0;
        if (consecutiveBreaches >= 2) {
            end("auto_rolled_back", String.format("customer error rate %.0f%% exceeded the abort threshold of %.0f%%",
                    errorRate * 100, active.abortErrorRate() * 100));
        }
    }

    private Fault start(String type, String target, Map<String, Object> params, int durationSeconds, Double abortErrorRate) {
        if (active != null) {
            throw new GuardrailViolation("only one fault at a time: " + active.id() + " (" + active.type() + " on " + active.target()
                    + ") is active until " + active.expiresAt() + "; remove it first");
        }
        if (durationSeconds < MIN_DURATION_S || durationSeconds > guard.maxDurationSeconds()) {
            throw new GuardrailViolation("duration_seconds must be between " + MIN_DURATION_S + " and " + guard.maxDurationSeconds());
        }
        double abort = abortErrorRate == null ? guard.defaultAbortErrorRate() : abortErrorRate;
        if (abort <= 0 || abort > guard.maxAbortErrorRate()) {
            throw new GuardrailViolation("abort_error_rate must be above 0 and at most " + guard.maxAbortErrorRate());
        }
        Instant now = clock.instant();
        long recent = history.stream().filter(f -> f.startedAt().isAfter(now.minus(RATE_WINDOW))).count();
        if (recent >= guard.maxInjectionsPerTenMinutes()) {
            throw new GuardrailViolation("rate limit: at most " + guard.maxInjectionsPerTenMinutes() + " injections per 10 minutes");
        }
        Map<String, Object> p = new LinkedHashMap<>(params);
        active = new Fault("F-" + sequence.incrementAndGet(), type, target, p, abort, now, now.plusSeconds(durationSeconds),
                "active", null, null);
        history.add(active);
        consecutiveBreaches = 0;
        return active;
    }

    private Fault end(String status, String reason) {
        Fault f = active;
        try {
            switch (f.type()) {
                case "latency", "connection_reset" -> toxiproxy.removeToxic(f.target(), TOXIC);
                case "outage" -> toxiproxy.setEnabled(f.target(), true);
                case "bad_flag" -> ops.setConfig("checkout", "flags." + f.params().get("flag"), "false");
                default -> throw new IllegalStateException("unknown fault type " + f.type());
            }
        } catch (RuntimeException e) {
            log.error("could not undo fault {}: {}", f.id(), e.toString());
            audit.record("undo_failed", Map.of("fault_id", f.id()), "error", e.toString());
        }
        Fault ended = f.ended(clock.instant(), status, reason);
        history.set(history.indexOf(f), ended);
        active = null;
        consecutiveBreaches = 0;
        audit.record("fault_" + status, Map.of("fault_id", f.id(), "type", f.type(), "target", f.target()), "ok", reason);
        return ended;
    }

    private String checkTarget(String target) {
        if (!guard.targets().contains(target)) {
            throw new GuardrailViolation("target '" + target + "' is not allowed; allowed targets: " + guard.targets());
        }
        return target;
    }
}
