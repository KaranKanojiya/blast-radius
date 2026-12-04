package dev.blastradius.mcp.api;

import java.time.Clock;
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

    public ControlApi(FaultService faults, AuditLog audit, ShopOpsClient ops) {
        this.faults = faults;
        this.audit = audit;
        this.ops = ops;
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

    /** Put the shop back to its defaults (config, flags, logs) for a fresh GameDay or eval run. */
    @PostMapping("/reset")
    public Map<String, Object> reset() {
        faults.stopAll("reset for a new GameDay");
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
