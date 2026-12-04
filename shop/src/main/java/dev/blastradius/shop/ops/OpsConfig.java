package dev.blastradius.shop.ops;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.springframework.stereotype.Component;

/**
 * Runtime settings that can change while the service runs: the knobs a GameDay fix turns
 * (timeouts, circuit breaker, retries), the feature flag a "bad deploy" flips, and a noise
 * switch used by the red-herring scenario. Every change is recorded with who made it.
 */
@Component
public class OpsConfig {

    public record Change(Instant at, String key, String from, String to, String actor) {
    }

    private record Setting(String defaultValue, Predicate<String> valid, String rule) {
    }

    private static final Map<String, Setting> SETTINGS = new LinkedHashMap<>();

    static {
        SETTINGS.put("payments.timeout-ms", new Setting("10000", v -> isInt(v, 100, 30000), "integer 100-30000"));
        SETTINGS.put("payments.circuit-breaker.enabled", new Setting("false", OpsConfig::isBool, "true or false"));
        SETTINGS.put("payments.retries", new Setting("0", v -> isInt(v, 0, 3), "integer 0-3"));
        SETTINGS.put("flags.pricing-v2", new Setting("false", OpsConfig::isBool, "true or false"));
        SETTINGS.put("noise.inventory-sync-errors", new Setting("false", OpsConfig::isBool, "true or false"));
    }

    private final Map<String, String> values = new LinkedHashMap<>();
    private final List<Change> changes = new ArrayList<>();

    public OpsConfig() {
        SETTINGS.forEach((k, s) -> values.put(k, s.defaultValue()));
    }

    public synchronized Map<String, String> all() {
        return new LinkedHashMap<>(values);
    }

    public synchronized String get(String key) {
        return values.get(key);
    }

    public int getInt(String key) {
        return Integer.parseInt(get(key));
    }

    public boolean getBool(String key) {
        return Boolean.parseBoolean(get(key));
    }

    public synchronized Change set(String key, String value, String actor) {
        Setting s = SETTINGS.get(key);
        if (s == null) {
            throw new IllegalArgumentException("unknown setting '" + key + "'; known: " + SETTINGS.keySet());
        }
        if (!s.valid().test(value)) {
            throw new IllegalArgumentException(key + " must be " + s.rule());
        }
        Change c = new Change(Instant.now(), key, values.put(key, value), value, actor == null ? "unknown" : actor);
        changes.add(c);
        return c;
    }

    public synchronized List<Change> changesSince(Instant from) {
        return changes.stream().filter(c -> !c.at().isBefore(from)).toList();
    }

    public synchronized void reset() {
        SETTINGS.forEach((k, s) -> values.put(k, s.defaultValue()));
        changes.clear();
    }

    private static boolean isInt(String v, int min, int max) {
        try {
            int i = Integer.parseInt(v);
            return i >= min && i <= max;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean isBool(String v) {
        return "true".equals(v) || "false".equals(v);
    }
}
