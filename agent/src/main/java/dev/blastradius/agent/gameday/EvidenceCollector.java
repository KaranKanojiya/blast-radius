package dev.blastradius.agent.gameday;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import dev.blastradius.agent.timeline.Timeline;
import dev.blastradius.agent.tools.McpTools;
import tools.jackson.databind.JsonNode;

/**
 * Captures the standard evidence the moment the observation window ends, while the fault is
 * still active, through the same read-only MCP tools the model uses. A small model then reasons
 * over a compact, timestamped pack instead of racing the fault's expiry with slow tool calls.
 */
@Component
public class EvidenceCollector {

    private static final Pattern NUMBERS = Pattern.compile("\\b[0-9a-f]{8}\\b|\\d+");

    private final McpTools tools;
    private final Timeline timeline;

    public EvidenceCollector(McpTools tools, Timeline timeline) {
        this.tools = tools;
        this.timeline = timeline;
    }

    public String collect() {
        StringBuilder sb = new StringBuilder();
        sb.append("customer health (last 30s): ").append(call("get_steady_state", Map.of())).append('\n');
        metric(sb, "payments_client_outcomes_rps");
        metric(sb, "payments_client_p95_ms");
        metric(sb, "order_outcomes_rps");
        metric(sb, "checkout_5xx_rps");
        metric(sb, "db_pool_pending");
        metric(sb, "db_pool_timeouts_rps");
        sb.append("checkout config: ").append(call("get_config", Map.of())).append('\n');
        sb.append("config and flag changes (last 15 min): ").append(changes()).append('\n');
        sb.append("checkout log lines (last 60s, WARN and above, grouped):\n").append(logs());
        return sb.toString();
    }

    private void metric(StringBuilder sb, String name) {
        sb.append(name).append(" (last 1m): ").append(call("query_metric", Map.of("name", name, "window", "1m"))).append('\n');
    }

    private String changes() {
        JsonNode list = tools.callJson("recent_changes", Map.of("since_minutes", 15));
        if (list.isEmpty()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode c : list) {
            sb.append(c.path("at").asString()).append(' ').append(c.path("key").asString()).append(": ")
                    .append(c.path("from").asString()).append(" -> ").append(c.path("to").asString())
                    .append(" by ").append(c.path("actor").asString()).append("; ");
        }
        return sb.toString();
    }

    /** Groups repeated log lines (numbers and ids masked) so 30 near-identical warnings become one line with a count. */
    private String logs() {
        JsonNode list = tools.callJson("recent_logs", Map.of("service", "checkout", "since_seconds", 60, "level", "WARN"));
        if (list.isEmpty()) {
            return "  (no warnings or errors)\n";
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> examples = new LinkedHashMap<>();
        for (JsonNode e : list) {
            String line = e.path("level").asString() + " " + e.path("logger").asString() + ": " + e.path("message").asString()
                    + (e.path("error").isNull() || e.path("error").isMissingNode() ? "" : " [" + e.path("error").asString() + "]");
            String key = NUMBERS.matcher(line).replaceAll("#");
            counts.merge(key, 1, Integer::sum);
            examples.putIfAbsent(key, line);
        }
        StringBuilder sb = new StringBuilder();
        for (String key : counts.keySet()) {
            sb.append("  ").append(counts.get(key)).append("x  ").append(examples.get(key)).append('\n');
        }
        return sb.toString();
    }

    private String call(String tool, Map<String, Object> args) {
        String result = tools.call(tool, args);
        timeline.emit("tool", tool, args.isEmpty() ? "{}" : args.toString(), Map.of("tool", tool, "collector", true));
        return result;
    }
}
