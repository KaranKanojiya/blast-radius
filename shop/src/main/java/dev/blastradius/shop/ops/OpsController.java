package dev.blastradius.shop.ops;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Operator endpoints: recent logs, runtime config and its change history. Internal network only. */
@RestController
@RequestMapping("/ops")
@Profile({"checkout", "payments"})
public class OpsController {

    public record ConfigUpdate(String key, String value) {
    }

    private final OpsLog log;
    private final OpsConfig config;

    public OpsController(OpsLog log, OpsConfig config) {
        this.log = log;
        this.config = config;
    }

    @GetMapping("/logs")
    public List<OpsLog.Event> logs(@RequestParam(defaultValue = "300") int sinceSeconds,
            @RequestParam(defaultValue = "WARN") String level, @RequestParam(defaultValue = "50") int limit) {
        return log.since(Instant.now().minusSeconds(Math.min(sinceSeconds, 3600)), level, Math.min(limit, 200));
    }

    @GetMapping("/config")
    public Map<String, String> config() {
        return config.all();
    }

    @PostMapping("/config")
    public OpsConfig.Change update(@RequestBody ConfigUpdate update, @RequestHeader(value = "X-Actor", required = false) String actor) {
        return config.set(update.key(), update.value(), actor);
    }

    @GetMapping("/changes")
    public List<OpsConfig.Change> changes(@RequestParam(defaultValue = "60") int sinceMinutes) {
        return config.changesSince(Instant.now().minusSeconds(Math.min(sinceMinutes, 1440) * 60L));
    }

    @PostMapping("/reset")
    public Map<String, String> reset() {
        config.reset();
        log.clear();
        return config.all();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
