package dev.blastradius.mcp.api;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.blastradius.mcp.guard.AuditLog;
import dev.blastradius.mcp.guard.FaultService;
import dev.blastradius.mcp.target.ShopOpsClient;
import dev.blastradius.mcp.target.Telemetry;

/**
 * Operator API next to the MCP endpoint: what is happening, what happened, and a kill switch.
 * The web UI uses it; the model never sees it.
 */
@RestController
@RequestMapping("/api")
public class ControlApi {

    private final FaultService faults;
    private final AuditLog audit;
    private final ShopOpsClient ops;
    private final Telemetry telemetry;

    public ControlApi(FaultService faults, AuditLog audit, ShopOpsClient ops, Telemetry telemetry) {
        this.faults = faults;
        this.audit = audit;
        this.ops = ops;
        this.telemetry = telemetry;
    }

    /** Live numbers for dashboards, read straight from Prometheus (not through the audited MCP tools). */
    @GetMapping("/live")
    public Map<String, Object> live() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("error_rate", telemetry.scalar("error_rate", "30s"));
        s.put("p95_latency_ms", Math.round(telemetry.scalar("p95_latency_ms", "30s")));
        s.put("throughput_rps", telemetry.scalar("throughput_rps", "30s"));
        s.put("checkout_busy_threads", (int) telemetry.scalar("checkout_busy_threads", "30s"));
        s.put("db_pool_pending", (int) telemetry.scalar("db_pool_pending", "30s"));
        s.put("active_fault", faults.active().map(Object.class::cast).orElse("none"));
        s.put("config", ops.config("checkout"));
        return s;
    }

    @GetMapping("/faults")
    public Map<String, Object> faults() {
        return Map.of("active", faults.active().map(Object.class::cast).orElse("none"), "history", faults.history());
    }

    @GetMapping("/audit")
    public List<AuditLog.Entry> audit() {
        return audit.all();
    }

    /** Kill switch: remove every fault right now. */
    @PostMapping("/stop")
    public Map<String, Object> stop() {
        faults.stopAll("kill switch pressed");
        return faults();
    }

    public record NoiseRequest(boolean enabled) {
    }

    /**
     * Operator-only switch for the red-herring scenario: turns the noisy inventory-sync job on or off.
     * Deliberately not an MCP tool, so a model can never create or hide noise.
     */
    @PostMapping("/noise")
    public Map<String, Object> noise(@org.springframework.web.bind.annotation.RequestBody NoiseRequest req) {
        ops.setConfig("checkout", "noise.inventory-sync-errors", String.valueOf(req.enabled()));
        audit.record("noise", Map.of("enabled", req.enabled()), "ok", "operator switch for the red-herring scenario");
        return Map.of("noise", req.enabled());
    }

    /** Put the shop back to its defaults (config, flags, logs) for a fresh GameDay or eval run. */
    @PostMapping("/reset")
    public Map<String, Object> reset() {
        faults.stopAll("reset for a new GameDay");
        faults.clearHistory();
        ops.services().forEach(ops::reset);
        return faults();
    }

    @Configuration
    static class ClockConfig {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }
}
