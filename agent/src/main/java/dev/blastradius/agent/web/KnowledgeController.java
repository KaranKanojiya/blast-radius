package dev.blastradius.agent.web;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.blastradius.agent.knowledge.KnowledgeBase;
import dev.blastradius.agent.knowledge.RetrievalEval;

/** Inspect the runbook knowledge base: status, search, re-ingest, retrieval evaluation. */
@RestController
@RequestMapping("/api/kb")
public class KnowledgeController {

    private final KnowledgeBase kb;
    private final RetrievalEval eval;

    public KnowledgeController(KnowledgeBase kb, RetrievalEval eval) {
        this.kb = kb;
        this.eval = eval;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of("ready", kb.ready(), "status", kb.status());
    }

    @GetMapping("/search")
    public ResponseEntity<?> search(@RequestParam String q, @RequestParam(defaultValue = "4") int k,
            @RequestParam(defaultValue = "hybrid") String method) {
        if (q.isBlank() || q.length() > 1000) {
            return ResponseEntity.badRequest().body(Map.of("error", "q must be 1-1000 characters"));
        }
        int top = Math.max(1, Math.min(k, 10));
        List<KnowledgeBase.Hit> hits = switch (method) {
            case "vector" -> kb.vector(q, top);
            case "keyword" -> kb.keyword(q, top);
            default -> kb.hybrid(q, top);
        };
        return ResponseEntity.ok(hits);
    }

    @PostMapping("/reingest")
    public Map<String, Object> reingest() {
        return Map.of("status", kb.ingestIfChanged(true));
    }

    @GetMapping("/eval")
    public RetrievalEval.Report evaluate() {
        return eval.run();
    }
}
