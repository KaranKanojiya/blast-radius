package dev.blastradius.mcp.target;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import dev.blastradius.mcp.BlastRadiusProperties;

/**
 * Named Prometheus queries. The model picks a metric by name and a window from a short list;
 * it never writes PromQL, so it can't run expensive or misleading queries.
 */
@Component
public class Telemetry {

    public static final Set<String> WINDOWS = Set.of("30s", "1m", "2m", "5m");

    private static final Map<String, String> QUERIES = new LinkedHashMap<>();

    static {
        QUERIES.put("error_rate", "sum(rate(loadgen_request_seconds_count{outcome!=\"ok\"}[W])) / clamp_min(sum(rate(loadgen_request_seconds_count[W])), 0.001)");
        QUERIES.put("p95_latency_ms", "histogram_quantile(0.95, sum by (le) (rate(loadgen_request_seconds_bucket[W]))) * 1000");
        QUERIES.put("throughput_rps", "sum(rate(loadgen_request_seconds_count[W]))");
        QUERIES.put("customer_outcomes_rps", "sum by (outcome) (rate(loadgen_request_seconds_count[W]))");
        QUERIES.put("order_outcomes_rps", "sum by (outcome) (rate(checkout_orders_total[W]))");
        QUERIES.put("checkout_5xx_rps", "sum by (status) (rate(http_server_requests_seconds_count{service=\"checkout\",status=~\"5..\"}[W]))");
        QUERIES.put("payments_client_p95_ms", "histogram_quantile(0.95, sum by (le) (rate(payments_client_seconds_bucket[W]))) * 1000");
        QUERIES.put("payments_client_outcomes_rps", "sum by (outcome) (rate(payments_client_seconds_count[W]))");
        QUERIES.put("checkout_busy_threads", "max(tomcat_threads_busy_threads{service=\"checkout\"})");
        QUERIES.put("checkout_max_threads", "max(tomcat_threads_config_max_threads{service=\"checkout\"})");
        QUERIES.put("db_pool_active", "max(hikaricp_connections_active{service=\"checkout\"})");
        QUERIES.put("db_pool_pending", "max(hikaricp_connections_pending{service=\"checkout\"})");
        QUERIES.put("db_pool_timeouts_rps", "sum(rate(hikaricp_connections_timeout_total{service=\"checkout\"}[W]))");
    }

    public record Sample(String labels, double value) {
    }

    private final RestClient http;

    public Telemetry(BlastRadiusProperties props) {
        this.http = RestClient.builder().baseUrl(props.prometheusUrl()).build();
    }

    public static List<String> names() {
        return List.copyOf(QUERIES.keySet());
    }

    public List<Sample> query(String name, String window) {
        String template = QUERIES.get(name);
        if (template == null) {
            throw new IllegalArgumentException("unknown metric '" + name + "'; known: " + QUERIES.keySet());
        }
        if (!WINDOWS.contains(window)) {
            throw new IllegalArgumentException("window must be one of " + WINDOWS);
        }
        return run(template.replace("[W]", "[" + window + "]"));
    }

    public double scalar(String name, String window) {
        List<Sample> samples = query(name, window);
        return samples.isEmpty() || Double.isNaN(samples.get(0).value()) ? 0.0 : samples.get(0).value();
    }

    @SuppressWarnings("unchecked")
    private List<Sample> run(String promql) {
        Map<String, Object> body = http.get().uri(u -> u.path("/api/v1/query").queryParam("query", "{q}").build(promql))
                .retrieve().body(Map.class);
        Map<String, Object> data = (Map<String, Object>) body.get("data");
        List<Map<String, Object>> result = (List<Map<String, Object>>) data.get("result");
        return result.stream().map(r -> {
            Map<String, String> metric = (Map<String, String>) r.get("metric");
            List<Object> value = (List<Object>) r.get("value");
            double v = Double.parseDouble(String.valueOf(value.get(1)));
            return new Sample(metric.isEmpty() ? "" : metric.toString(), Math.round(v * 1000) / 1000.0);
        }).toList();
    }
}
