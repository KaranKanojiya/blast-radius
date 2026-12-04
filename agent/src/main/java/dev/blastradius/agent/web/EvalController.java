package dev.blastradius.agent.web;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.blastradius.agent.gameday.EvalService;

/** Start an eval (all scenarios × baseline and RAG by default) and follow its progress. */
@RestController
@RequestMapping("/api/evals")
public class EvalController {

    public record EvalRequest(List<String> scenarios, List<String> arms) {
    }

    private final EvalService evals;

    public EvalController(EvalService evals) {
        this.evals = evals;
    }

    @PostMapping("/run")
    public ResponseEntity<Map<String, Object>> run(@RequestBody(required = false) EvalRequest req) {
        boolean started = evals.start(req == null ? null : req.scenarios(), req == null ? null : req.arms());
        return started ? ResponseEntity.accepted().body(Map.of("started", true))
                : ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "an eval or GameDay is already running"));
    }

    @GetMapping
    public EvalService.Status status() {
        return evals.status();
    }
}
