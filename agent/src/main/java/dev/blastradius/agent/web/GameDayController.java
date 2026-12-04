package dev.blastradius.agent.web;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import dev.blastradius.agent.gameday.EvalService;
import dev.blastradius.agent.gameday.GameDayService;
import dev.blastradius.agent.gameday.ReportWriter;
import dev.blastradius.agent.timeline.ApprovalGate;
import dev.blastradius.agent.timeline.Timeline;
import dev.blastradius.agent.tools.ControlClient;

/** The web UI's API: start a run, stream its timeline, answer approvals, stop, reset, read reports. */
@RestController
@RequestMapping("/api")
public class GameDayController {

    public record StartRequest(String mode, String goal, Boolean cleanStart, Boolean useRunbooks) {
    }

    public record Decision(boolean approved) {
    }

    private final GameDayService gameDays;
    private final Timeline timeline;
    private final ApprovalGate approvals;
    private final ControlClient control;
    private final ReportWriter reports;
    private final EvalService evals;

    public GameDayController(GameDayService gameDays, Timeline timeline, ApprovalGate approvals, ControlClient control, ReportWriter reports,
            EvalService evals) {
        this.gameDays = gameDays;
        this.timeline = timeline;
        this.approvals = approvals;
        this.control = control;
        this.reports = reports;
        this.evals = evals;
    }

    @PostMapping("/gameday")
    public ResponseEntity<Map<String, Object>> start(@RequestBody StartRequest req) {
        String mode = "investigate".equals(req.mode()) ? "investigate" : "gameday";
        String goal = req.goal() == null ? "" : req.goal().strip();
        if (goal.isEmpty() || goal.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of("error", "goal must be 1-500 characters"));
        }
        if (evals.isRunning()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "an eval is running; stop it first"));
        }
        if (!gameDays.start(mode, goal, req.cleanStart() == null || req.cleanStart(), req.useRunbooks() == null || req.useRunbooks())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "a run is already in progress"));
        }
        return ResponseEntity.accepted().body(Map.of("mode", mode, "goal", goal));
    }

    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events() {
        return timeline.subscribe();
    }

    /** The current timeline as a plain list (for snapshots and scripts that don't want a stream). */
    @GetMapping("/timeline")
    public List<Timeline.Event> timeline() {
        return timeline.snapshot();
    }

    @PostMapping("/approvals/{id}")
    public ResponseEntity<Map<String, Object>> decide(@PathVariable String id, @RequestBody Decision d) {
        return approvals.decide(id, d.approved()) ? ResponseEntity.ok(Map.of("id", id, "approved", d.approved()))
                : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "no pending approval " + id));
    }

    @GetMapping("/live")
    public Map<String, Object> live() {
        Map<String, Object> live = new java.util.LinkedHashMap<>(control.live());
        live.put("running", gameDays.isRunning() || evals.isRunning());
        return live;
    }

    @PostMapping("/stop")
    public Map<String, Object> stop() {
        evals.cancel();
        gameDays.stop();
        return Map.of("stopped", true);
    }

    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> reset() {
        if (gameDays.isRunning() || evals.isRunning()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "stop the running GameDay first"));
        }
        control.reset();
        timeline.clear();
        return ResponseEntity.ok(Map.of("reset", true));
    }

    @GetMapping("/reports")
    public List<String> reports() {
        return reports.list();
    }

    @GetMapping(path = "/reports/{name}", produces = "text/markdown;charset=UTF-8")
    public String report(@PathVariable String name) {
        return reports.read(name);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
