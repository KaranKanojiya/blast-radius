package dev.blastradius.mcp;

import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where the target system lives, and the guardrails every experiment must respect.
 */
@ConfigurationProperties("blast-radius")
public record BlastRadiusProperties(
        @DefaultValue("http://localhost:8474") String toxiproxyUrl,
        @DefaultValue("http://localhost:9090") String prometheusUrl,
        @DefaultValue Map<String, String> services,
        @DefaultValue Guard guard) {

    public record Guard(
            @DefaultValue({"payments", "postgres"}) List<String> targets,
            @DefaultValue("pricing-v2") List<String> flags,
            @DefaultValue({"payments.timeout-ms", "payments.circuit-breaker.enabled", "payments.retries", "flags.pricing-v2"}) List<String> configKeys,
            @DefaultValue("300") int maxDurationSeconds,
            @DefaultValue("0.5") double maxAbortErrorRate,
            @DefaultValue("0.25") double defaultAbortErrorRate,
            @DefaultValue("5") int maxInjectionsPerTenMinutes) {
    }
}
