package dev.blastradius.mcp.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.blastradius.mcp.BlastRadiusProperties;
import dev.blastradius.mcp.guard.AuditLog;
import dev.blastradius.mcp.guard.FaultService;
import dev.blastradius.mcp.guard.GuardrailViolation;
import dev.blastradius.mcp.target.ShopOpsClient;
import dev.blastradius.mcp.target.Telemetry;

/**
 * The tools an agent sees. Read-only tools observe; inject and remediate tools change the
 * target system and are marked "[changes the system]" so hosts can ask a human first.
 * Every call, accepted or refused, lands in the audit log.
 */
@Component
public class GameDayTools {

    private static final String CHANGES = "[changes the system] ";

    private final FaultService faults;
    private final Telemetry telemetry;
    private final ShopOpsClient ops;
    private final AuditLog audit;
    private final List<String> configKeys;

    public GameDayTools(FaultService faults, Telemetry telemetry, ShopOpsClient ops, AuditLog audit, BlastRadiusProperties props) {
        this.faults = faults;
        this.telemetry = telemetry;
        this.ops = ops;
        this.audit = audit;
        this.configKeys = props.guard().configKeys();
    }

    // ── observe ─────────────────────────────────────────────────────────────

    @Tool(description = "Customer-facing health right now (last 30s): error rate, p95 latency, throughput, checkout threads "
            + "and database pool. Call before injecting a fault to record the steady state, and after a fix to verify it.")
    public Map<String, Object> get_steady_state() {
        return call("get_steady_state", Map.of(), () -> {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("error_rate", telemetry.scalar("error_rate", "30s"));
            s.put("p95_latency_ms", Math.round(telemetry.scalar("p95_latency_ms", "30s")));
            s.put("throughput_rps", telemetry.scalar("throughput_rps", "30s"));
            s.put("checkout_busy_threads", (int) telemetry.scalar("checkout_busy_threads", "30s"));
            s.put("checkout_max_threads", (int) telemetry.scalar("checkout_max_threads", "30s"));
            s.put("db_pool_active", (int) telemetry.scalar("db_pool_active", "30s"));
            s.put("db_pool_pending", (int) telemetry.scalar("db_pool_pending", "30s"));
            s.put("active_fault", faults.active().map(FaultService.Fault::id).orElse("none"));
            return s;
        });
    }

    @Tool(description = "Read one named metric over a time window. Names: error_rate, p95_latency_ms, throughput_rps, "
            + "customer_outcomes_rps, order_outcomes_rps, checkout_5xx_rps, payments_client_p95_ms, payments_client_outcomes_rps, "
            + "checkout_busy_threads, checkout_max_threads, db_pool_active, db_pool_pending, db_pool_timeouts_rps.")
    public List<Telemetry.Sample> query_metric(@ToolParam(description = "metric name from the list") String name,
            @ToolParam(description = "one of 30s, 1m, 2m, 5m") String window) {
        return call("query_metric", Map.of("name", name, "window", window), () -> telemetry.query(name, window));
    }

    @Tool(description = "Recent log events from a service (checkout or payments), WARN and above by default, newest last.")
    public List<Map<String, Object>> recent_logs(@ToolParam(description = "checkout or payments") String service,
            @ToolParam(description = "how far back, 10-600 seconds") int since_seconds,
            @ToolParam(description = "minimum level: INFO, WARN or ERROR", required = false) String level) {
        int since = Math.max(10, Math.min(since_seconds, 600));
        String lvl = level == null || level.isBlank() ? "WARN" : level;
        return call("recent_logs", Map.of("service", service, "since_seconds", since, "level", lvl),
                () -> ops.logs(service, since, lvl, 30));
    }

    @Tool(description = "Configuration and feature-flag changes on checkout in the last N minutes, with who made them. "
            + "Use it to spot a recent deploy or flag flip.")
    public List<Map<String, Object>> recent_changes(@ToolParam(description = "minutes to look back, 1-120") int since_minutes) {
        int since = Math.max(1, Math.min(since_minutes, 120));
        return call("recent_changes", Map.of("since_minutes", since), () -> ops.changes("checkout", since));
    }

    @Tool(description = "Current runtime configuration of checkout (timeouts, circuit breaker, retries, flags).")
    public Map<String, String> get_config() {
        return call("get_config", Map.of(), () -> ops.config("checkout"));
    }

    @Tool(description = "The active fault (at most one) and the history of faults in this session.")
    public Map<String, Object> list_faults() {
        return call("list_faults", Map.of(), () -> Map.of("active", faults.active().map(Object.class::cast).orElse("none"),
                "history", faults.history()));
    }

    // ── inject ──────────────────────────────────────────────────────────────

    @Tool(description = CHANGES + "Add network latency on a dependency. Targets: payments, postgres. Expires on its own; "
            + "rolled back automatically if the customer error rate stays above abort_error_rate.")
    public FaultService.Fault inject_latency(@ToolParam(description = "payments or postgres") String target,
            @ToolParam(description = "added latency, 50-5000 ms") int latency_ms,
            @ToolParam(description = "how long, 10-300 seconds") int duration_seconds,
            @ToolParam(description = "abort above this error rate, e.g. 0.25 (max 0.5)", required = false) Double abort_error_rate) {
        return call("inject_latency", args("target", target, "latency_ms", latency_ms, "duration_seconds", duration_seconds, "abort_error_rate", abort_error_rate),
                () -> faults.injectLatency(target, latency_ms, duration_seconds, abort_error_rate));
    }

    @Tool(description = CHANGES + "Make a dependency unreachable (connections refused). Targets: payments, postgres.")
    public FaultService.Fault inject_outage(@ToolParam(description = "payments or postgres") String target,
            @ToolParam(description = "how long, 10-300 seconds") int duration_seconds,
            @ToolParam(description = "abort above this error rate (max 0.5)", required = false) Double abort_error_rate) {
        return call("inject_outage", args("target", target, "duration_seconds", duration_seconds, "abort_error_rate", abort_error_rate),
                () -> faults.injectOutage(target, duration_seconds, abort_error_rate));
    }

    @Tool(description = CHANGES + "Reset 30% of connections to a dependency, simulating a flaky network. Targets: payments, postgres.")
    public FaultService.Fault inject_connection_reset(@ToolParam(description = "payments or postgres") String target,
            @ToolParam(description = "how long, 10-300 seconds") int duration_seconds,
            @ToolParam(description = "abort above this error rate (max 0.5)", required = false) Double abort_error_rate) {
        return call("inject_connection_reset", args("target", target, "duration_seconds", duration_seconds, "abort_error_rate", abort_error_rate),
                () -> faults.injectConnectionReset(target, duration_seconds, abort_error_rate));
    }

    @Tool(description = CHANGES + "Simulate a bad deploy by turning on a feature flag. Allowed flags: pricing-v2.")
    public FaultService.Fault inject_bad_flag(@ToolParam(description = "flag name, e.g. pricing-v2") String flag,
            @ToolParam(description = "how long, 10-300 seconds") int duration_seconds,
            @ToolParam(description = "abort above this error rate (max 0.5)", required = false) Double abort_error_rate) {
        return call("inject_bad_flag", args("flag", flag, "duration_seconds", duration_seconds, "abort_error_rate", abort_error_rate),
                () -> faults.injectFlag(flag, duration_seconds, abort_error_rate));
    }

    // ── remediate ───────────────────────────────────────────────────────────

    @Tool(description = CHANGES + "Remove the active fault by id (for example F-1) and restore the dependency.")
    public FaultService.Fault remove_fault(@ToolParam(description = "fault id from list_faults") String fault_id) {
        return call("remove_fault", Map.of("fault_id", fault_id), () -> faults.remove(fault_id, "removed by agent"));
    }

    @Tool(description = CHANGES + "Change one checkout setting. Keys: payments.timeout-ms (100-30000), "
            + "payments.circuit-breaker.enabled (true/false; also turns on the 'order pending' fallback), "
            + "payments.retries (0-3), flags.pricing-v2 (true/false).")
    public Map<String, Object> set_config(@ToolParam(description = "setting key") String key, @ToolParam(description = "new value") String value) {
        return call("set_config", Map.of("key", key, "value", value), () -> {
            if (!configKeys.contains(key)) {
                throw new GuardrailViolation("key '" + key + "' cannot be changed; allowed keys: " + configKeys);
            }
            return ops.setConfig("checkout", key, value);
        });
    }

    private <T> T call(String tool, Map<String, Object> args, Supplier<T> body) {
        try {
            T result = body.get();
            audit.record(tool, args, "ok", null);
            return result;
        } catch (GuardrailViolation e) {
            audit.record(tool, args, "refused", e.getMessage());
            throw e;
        } catch (RuntimeException e) {
            audit.record(tool, args, "error", e.getMessage());
            throw e;
        }
    }

    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put((String) kv[i], kv[i + 1]);
            }
        }
        return m;
    }
}
