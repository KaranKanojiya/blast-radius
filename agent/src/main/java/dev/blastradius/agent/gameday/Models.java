package dev.blastradius.agent.gameday;

import java.util.List;

/** The structured outputs the model must produce. Each is validated before anything acts on it. */
public final class Models {

    private Models() {
    }

    /**
     * @param faultType latency, outage, connection_reset or bad_flag
     * @param target    payments or postgres; for bad_flag the flag name (pricing-v2)
     */
    public record ExperimentPlan(String hypothesis, String faultType, String target, Integer latencyMs,
            int durationSeconds, double abortErrorRate, String successCriteria) {
    }

    public record FixStep(String key, String value, String reason) {
    }

    /**
     * @param category  one of {@link #CATEGORIES}
     * @param citations ids of the runbook excerpts the diagnosis relied on (only ids that were actually retrieved survive validation)
     */
    public record Diagnosis(String customerImpact, String rootCause, String category, List<String> evidence,
            List<FixStep> fix, String confidence, List<String> citations) {
    }

    public static final List<String> CATEGORIES = List.of("dependency_latency", "dependency_outage", "database_latency",
            "database_outage", "bad_deploy", "network_flakiness", "no_fault");

    public static final List<String> FAULT_TYPES = List.of("latency", "outage", "connection_reset", "bad_flag");
}
