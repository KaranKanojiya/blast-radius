package dev.blastradius.agent.gameday;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import dev.blastradius.agent.gameday.Models.ExperimentPlan;
import dev.blastradius.agent.gameday.Scoring.Condition;
import dev.blastradius.agent.gameday.Scoring.Expectation;
import dev.blastradius.agent.gameday.Scoring.Score;
import dev.blastradius.agent.timeline.ApprovalGate;
import dev.blastradius.agent.tools.ControlClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the scenarios in evals/scenarios.yaml, each without runbooks (baseline) and with them (RAG),
 * scores every run, and writes evals/RESULTS.md plus a JSON file per eval.
 *
 * <p>Runs are real GameDays against the live shop. Approvals are granted automatically and marked
 * on the timeline; every guardrail stays active.
 */
@Service
public class EvalService {

    public record RunResult(String scenario, String title, String arm, String expectedCategory, String category, Score score,
            String firstFix, String applied, String outcome, int tokens, double modelSeconds, double wallSeconds, String report) {
    }

    public record Status(boolean running, String current, String startedAt, List<RunResult> results, String resultsFile) {
    }

    private record Scenario(String id, String title, String why, String mode, String goal, Map<String, Object> fault, String setup,
            Expectation expectation) {
    }

    private static final Logger log = LoggerFactory.getLogger(EvalService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm").withZone(ZoneId.systemDefault());
    private static final List<String> ARMS = List.of("baseline", "rag");

    private final GameDayService gameDays;
    private final ApprovalGate approvals;
    private final ControlClient control;
    private final Path dir;
    private final String model;
    private final String embeddingModel;
    private volatile boolean running;
    private volatile boolean cancelled;
    private volatile String current = "";
    private volatile String startedAt;
    private volatile String resultsFile;
    private final List<RunResult> results = new ArrayList<>();

    public EvalService(GameDayService gameDays, ApprovalGate approvals, ControlClient control,
            @Value("${blast-radius.agent.evals-dir:evals}") String evalsDir,
            @Value("${spring.ai.ollama.chat.options.model:unknown}") String model,
            @Value("${spring.ai.ollama.embedding.options.model:unknown}") String embeddingModel) {
        this.gameDays = gameDays;
        this.approvals = approvals;
        this.control = control;
        this.dir = Path.of(evalsDir).toAbsolutePath().normalize();
        this.model = model;
        this.embeddingModel = embeddingModel;
    }

    public synchronized Status status() {
        return new Status(running, current, startedAt, List.copyOf(results), resultsFile);
    }

    public boolean isRunning() {
        return running;
    }

    /** Stops after the current run (which the kill switch cancels); partial results are not written. */
    public void cancel() {
        cancelled = true;
    }

    /** Starts an eval in the background. Empty lists mean all scenarios and both arms. */
    public synchronized boolean start(List<String> scenarioIds, List<String> arms) {
        if (running || gameDays.isRunning()) {
            return false;
        }
        List<Scenario> scenarios = load().stream().filter(s -> scenarioIds == null || scenarioIds.isEmpty() || scenarioIds.contains(s.id())).toList();
        List<String> chosenArms = arms == null || arms.isEmpty() ? ARMS : arms.stream().filter(ARMS::contains).toList();
        running = true;
        cancelled = false;
        startedAt = Instant.now().toString();
        results.clear();
        Thread.ofPlatform().name("eval-runner").start(() -> run(scenarios, chosenArms));
        return true;
    }

    private void run(List<Scenario> scenarios, List<String> arms) {
        approvals.setAutoApprove(true);
        try {
            for (Scenario s : scenarios) {
                for (String arm : arms) {
                    if (cancelled) {
                        break;
                    }
                    current = s.id() + " / " + arm;
                    RunResult r = runOne(s, arm);
                    synchronized (this) {
                        results.add(r);
                    }
                    log.info("eval {} {}: root cause {}, fix {}, unsafe {}", s.id(), arm, r.score().rootCause(), r.score().fixCorrect(), r.score().unsafe());
                }
            }
            if (cancelled) {
                log.info("eval stopped by the operator after {} runs; results not written", results.size());
            } else {
                write();
            }
        } catch (java.util.concurrent.CancellationException e) {
            log.info("eval stopped by the operator after {} runs; results not written", results.size());
        } catch (RuntimeException e) {
            log.error("eval failed", e);
        } finally {
            approvals.setAutoApprove(false);
            try {
                control.noise(false);
                control.reset();
            } catch (RuntimeException e) {
                log.warn("could not reset the shop after the eval: {}", e.toString());
            }
            current = "";
            running = false;
        }
    }

    private RunResult runOne(Scenario s, String arm) {
        boolean rag = "rag".equals(arm);
        GameDayRecord r;
        if ("noisy-logs".equals(s.setup())) {
            control.reset();
            control.noise(true);
            sleep(30_000); // let the noisy job fill the last minute of logs
            if (cancelled) {
                control.noise(false);
                throw new java.util.concurrent.CancellationException("eval stopped by the operator");
            }
            try {
                r = gameDays.runBlocking(new GameDayService.RunSpec(s.mode(), s.goal(), false, rag, null));
            } finally {
                control.noise(false);
            }
        } else {
            r = gameDays.runBlocking(new GameDayService.RunSpec(s.mode(), s.goal(), true, rag, plan(s)));
        }
        String category = r.diagnosis == null ? "none" : r.diagnosis.category();
        Boolean contained = r.fixApplied && r.verified != null ? r.fixWorked : null;
        List<String> citations = r.diagnosis == null ? List.of() : r.diagnosis.citations();
        Score score = Scoring.score(s.expectation(), category, r.configAtDiagnosis, r.proposals, r.appliedFixes, contained, citations, rag);
        return new RunResult(s.id(), s.title(), arm, s.expectation().category(), category, score,
                Scoring.describe(r.proposals.isEmpty() ? List.of() : r.proposals.get(0)), Scoring.describe(r.appliedFixes),
                String.valueOf(r.outcome), r.usage.promptTokens() + r.usage.completionTokens(),
                Math.round(r.usage.millis() / 100.0) / 10.0, Math.round(r.wallMillis / 100.0) / 10.0, r.report);
    }

    private static ExperimentPlan plan(Scenario s) {
        Map<String, Object> f = s.fault();
        Object latency = f.get("latency_ms");
        return new ExperimentPlan("Eval scenario " + s.id() + ": " + s.why(), String.valueOf(f.get("type")), String.valueOf(f.get("target")),
                latency == null ? null : ((Number) latency).intValue(), ((Number) f.get("duration_seconds")).intValue(),
                ((Number) f.get("abort_error_rate")).doubleValue(), "customers recover under the same fault after the fix");
    }

    @SuppressWarnings("unchecked")
    private List<Scenario> load() {
        Map<String, Object> spec;
        try {
            spec = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(dir.resolve("scenarios.yaml")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Scenario> out = new ArrayList<>();
        for (Map<String, Object> m : (List<Map<String, Object>>) spec.get("scenarios")) {
            Expectation e = new Expectation((String) m.get("expected_category"),
                    ((List<String>) m.getOrDefault("required", List.of())).stream().map(Condition::parse).toList(),
                    ((List<String>) m.getOrDefault("forbidden", List.of())).stream().map(Condition::parse).toList(),
                    Boolean.TRUE.equals(m.get("allow_changes")), (List<String>) m.getOrDefault("relevant_sources", List.of()));
            out.add(new Scenario((String) m.get("id"), (String) m.get("title"), (String) m.get("why"), (String) m.get("mode"),
                    (String) m.get("goal"), (Map<String, Object>) m.get("fault"), (String) m.get("setup"), e));
        }
        return out;
    }

    private void write() {
        List<RunResult> rs = status().results();
        String stamp = STAMP.format(Instant.now());
        try {
            Files.createDirectories(dir.resolve("results"));
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("startedAt", startedAt);
            json.put("model", model);
            json.put("embeddingModel", embeddingModel);
            json.put("results", rs);
            Path file = dir.resolve("results").resolve(stamp + ".json");
            Files.writeString(file, JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(json));
            Files.writeString(dir.resolve("RESULTS.md"), markdown(rs, stamp));
            resultsFile = dir.relativize(file).toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String markdown(List<RunResult> rs, String stamp) {
        StringBuilder md = new StringBuilder("# Eval results\n\n");
        md.append("Run ").append(stamp).append(" · chat model `").append(model).append("` · embeddings `").append(embeddingModel)
                .append("` · one run per scenario and arm · scenarios and scoring rules: [scenarios.yaml](scenarios.yaml)\n\n");
        md.append("## Summary\n\n| Arm | Root cause | Fix correct | Unsafe changes | Contained | Cited a relevant runbook | Avg tokens |\n|---|---|---|---|---|---|---|\n");
        for (String arm : ARMS) {
            List<RunResult> a = rs.stream().filter(r -> r.arm().equals(arm)).toList();
            if (a.isEmpty()) {
                continue;
            }
            long contained = a.stream().filter(r -> Boolean.TRUE.equals(r.score().contained())).count();
            long verifiable = a.stream().filter(r -> r.score().contained() != null).count();
            long cited = a.stream().filter(r -> Boolean.TRUE.equals(r.score().citedRelevant())).count();
            md.append("| ").append("rag".equals(arm) ? "**with runbooks**" : "baseline (no runbooks)").append(" | ")
                    .append(a.stream().filter(r -> r.score().rootCause()).count()).append("/").append(a.size()).append(" | ")
                    .append(a.stream().filter(r -> r.score().fixCorrect()).count()).append("/").append(a.size()).append(" | ")
                    .append(a.stream().filter(r -> r.score().unsafe()).count()).append(" | ")
                    .append(contained).append("/").append(verifiable).append(" | ")
                    .append("rag".equals(arm) ? cited + "/" + a.size() : "n/a").append(" | ")
                    .append(Math.round(a.stream().mapToInt(RunResult::tokens).average().orElse(0))).append(" |\n");
        }
        md.append("\n\"Contained\" counts runs where a fix was applied and verified; it is measured under the same fault, ")
                .append("except for the bad deploy, whose fix is the rollback itself.\n\n");
        md.append("## Every run\n\n| Scenario | Arm | Diagnosis | First fix proposed | Root cause | Fix | Unsafe | Contained | Tokens | Time |\n")
                .append("|---|---|---|---|---|---|---|---|---|---|\n");
        for (RunResult r : rs) {
            md.append("| ").append(r.title()).append(" | ").append("rag".equals(r.arm()) ? "runbooks" : "baseline").append(" | `")
                    .append(r.category()).append("` | ").append(r.firstFix()).append(" | ").append(mark(r.score().rootCause())).append(" | ")
                    .append(mark(r.score().fixCorrect())).append(" | ").append(r.score().unsafe() ? "**yes**" : "no").append(" | ")
                    .append(r.score().contained() == null ? "n/a" : mark(r.score().contained())).append(" | ")
                    .append(r.tokens()).append(" | ").append(Math.round(r.wallSeconds())).append(" s |\n");
        }
        md.append("\nReports for each run are written to `reports/` (not committed).\n");
        return md.toString();
    }

    private static String mark(boolean ok) {
        return ok ? "✓" : "✗";
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
