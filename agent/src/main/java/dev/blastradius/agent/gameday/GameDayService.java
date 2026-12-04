package dev.blastradius.agent.gameday;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.stereotype.Service;

import dev.blastradius.agent.AgentProperties;
import dev.blastradius.agent.knowledge.KnowledgeBase;
import dev.blastradius.agent.gameday.Models.Diagnosis;
import dev.blastradius.agent.gameday.Models.ExperimentPlan;
import dev.blastradius.agent.gameday.Models.FixStep;
import dev.blastradius.agent.timeline.ApprovalGate;
import dev.blastradius.agent.timeline.Timeline;
import dev.blastradius.agent.tools.ControlClient;
import dev.blastradius.agent.tools.McpTools;
import tools.jackson.databind.JsonNode;

/**
 * Runs a GameDay as a fixed sequence of steps with the model doing the reasoning inside each:
 *
 * <pre>
 *  steady state -> plan (model) -> APPROVE -> inject -> observe -> investigate (model + read-only tools)
 *  -> diagnose (model) -> APPROVE fix -> apply -> verify -> clean up -> report
 * </pre>
 *
 * The order is enforced in code, so a small local model can't skip the approval or the
 * verification. Changes to the system happen only here, never inside a model tool call.
 */
@Service
public class GameDayService {

    private static final Logger log = LoggerFactory.getLogger(GameDayService.class);
    private static final List<String> FIX_KEYS = List.of("payments.timeout-ms", "payments.circuit-breaker.enabled", "payments.retries", "flags.pricing-v2");

    private final ChatClient chat;
    private final McpTools tools;
    private final ControlClient control;
    private final Timeline timeline;
    private final ApprovalGate approvals;
    private final ReportWriter reports;
    private final EvidenceCollector evidence;
    private final KnowledgeBase knowledge;
    private final AgentProperties props;
    private final ExecutorService runner = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean cancelled;

    public GameDayService(ChatClient.Builder chat, McpTools tools, ControlClient control, Timeline timeline,
            ApprovalGate approvals, ReportWriter reports, EvidenceCollector evidence, KnowledgeBase knowledge, AgentProperties props) {
        this.chat = chat.build();
        this.tools = tools;
        this.control = control;
        this.timeline = timeline;
        this.approvals = approvals;
        this.reports = reports;
        this.evidence = evidence;
        this.knowledge = knowledge;
        this.props = props;
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * @param mode       "gameday" (inject a fault) or "investigate" (diagnose whatever is happening now)
     * @param cleanStart GameDay only: remove faults and restore default settings first, so earlier runs can't skew this one
     */
    public boolean start(String mode, String goal, boolean cleanStart, boolean useRunbooks) {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        RunSpec spec = new RunSpec(mode, goal, cleanStart, useRunbooks, null);
        runner.submit(() -> {
            try {
                execute(spec);
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    /** One run as the eval sees it: fixed plan optional, returns the record when finished. */
    record RunSpec(String mode, String goal, boolean cleanStart, boolean useRunbooks, ExperimentPlan fixedPlan) {
    }

    /** Runs synchronously on the caller's thread (used by the evals). Fails if another run is in progress. */
    GameDayRecord runBlocking(RunSpec spec) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("a run is already in progress");
        }
        try {
            return execute(spec);
        } finally {
            running.set(false);
        }
    }

    private GameDayRecord execute(RunSpec spec) {
        cancelled = false;
        timeline.clear();
        GameDayRecord record = new GameDayRecord(spec.mode(), spec.goal());
        record.useRunbooks = spec.useRunbooks();
        long started = System.currentTimeMillis();
        try {
            if (spec.cleanStart() && !"investigate".equals(spec.mode())) {
                control.reset();
                timeline.emit("step", "Clean start", "Faults removed and shop settings restored to defaults.", null);
                observe(20, "Waiting for metrics to reflect the clean state");
            }
            if ("investigate".equals(spec.mode())) {
                investigateRun(record);
            } else {
                gameDayRun(record, spec.fixedPlan());
            }
        } catch (CancellationException e) {
            record.outcome = "stopped";
            timeline.emit("warning", "Stopped", "The GameDay was stopped by the operator.", null);
        } catch (RuntimeException e) {
            log.error("GameDay failed", e);
            record.outcome = "failed: " + e.getMessage();
            timeline.emit("warning", "GameDay failed", e.getMessage(), null);
        } finally {
            try {
                String summary = summary(record);
                timeline.emit("step", "Model usage", record.usage.summary(), record.usage.toMap());
                record.report = reports.write(record, summary);
                timeline.emit("done", "Report written", record.report, Map.of("report", record.report, "outcome", String.valueOf(record.outcome),
                        "usage", record.usage.toMap()));
            } catch (RuntimeException e) {
                log.error("report failed", e);
            }
            record.wallMillis = System.currentTimeMillis() - started;
        }
        return record;
    }

    public void stop() {
        cancelled = true;
        approvals.cancelAll();
        control.stop();
    }

    // ── the two runs ───────────────────────────────────────────────────────

    private void gameDayRun(GameDayRecord r, ExperimentPlan fixedPlan) {
        timeline.emit("step", "GameDay started", r.goal, Map.of("mode", "gameday"));
        r.baseline = measure("Steady state before the experiment");
        warnIfSettingsChanged();

        ExperimentPlan plan = fixedPlan != null ? validate(fixedPlan)
                : validate(structured(r, "plan", Prompts.PLAN, "User question: " + r.goal + "\nCurrent steady state: " + r.baseline, ExperimentPlan.class));
        r.plan = plan;
        timeline.emit("step", fixedPlan != null ? "Experiment plan (fixed by the eval scenario)" : "Experiment plan", describe(plan), plan);
        if (!approvals.request("Approve this experiment?", describe(plan), plan)) {
            r.outcome = "experiment declined";
            return;
        }
        checkCancelled();
        r.faultId = inject(plan);
        observe(props.observeSeconds(), "Observing the system under the fault");
        r.during = measure("Customer impact during the fault");

        diagnoseAndFix(r, "A GameDay experiment is running: " + describe(plan) + "\nExplain how the system responded and why.");
        cleanUp(r);
        r.after = measure("Steady state after clean-up");
        if (r.outcome == null) {
            r.outcome = "completed";
        }
    }

    private void investigateRun(GameDayRecord r) {
        timeline.emit("step", "Investigation started", r.goal, Map.of("mode", "investigate"));
        r.during = measure("Customer health now");
        diagnoseAndFix(r, "Reported symptom: " + r.goal + "\nFind out whether customers are affected and why.");
        if (r.outcome == null) {
            r.outcome = "completed";
        }
    }

    private void diagnoseAndFix(GameDayRecord r, String context) {
        checkCancelled();
        String pack = evidence.collect();
        r.evidence = pack;
        timeline.emit("step", "Evidence collected", pack, null);

        checkCancelled();
        timeline.emit("step", "Investigating", "The model reads the evidence and may call up to " + props.maxToolCalls()
                + " more read-only tools.", null);
        String findings = clean(complete(r, "investigate", chat.prompt().system(Prompts.INVESTIGATE)
                .user(context + "\n\nEvidence collected just now:\n" + pack)
                .toolCallbacks(tools.readOnlyForModel(props.maxToolCalls()))
                .options(OllamaChatOptions.builder().temperature(0.0).disableThinking())));
        r.findings = findings;
        timeline.emit("step", "Findings", findings, null);

        checkCancelled();
        String guidance = retrieveRunbooks(r, findings, pack);
        Set<String> citable = r.runbooks.stream().map(KnowledgeBase.Hit::id).collect(Collectors.toSet());
        Diagnosis d = sanitize(structured(r, "diagnose", Prompts.DIAGNOSE, "Investigation findings:\n" + findings + guidance, Diagnosis.class),
                citable);
        r.diagnosis = d;
        r.proposals.add(d.fix());
        r.configAtDiagnosis = settings();
        timeline.emit("step", "Diagnosis: " + d.category(), d.rootCause(), d);

        // Apply, verify, and if the impact is not contained, let the model refine the fix once.
        List<FixStep> fix = d.fix();
        for (int round = 1; round <= 2 && !fix.isEmpty(); round++) {
            if (!applyAndVerify(r, fix, round)) {
                return;
            }
            if (r.fixWorked || round == 2) {
                return;
            }
            checkCancelled();
            timeline.emit("step", "Refining the fix", "The first fix did not contain the impact; asking the model why and for a stronger one.", null);
            Diagnosis refined = sanitize(structured(r, "refine", Prompts.REFINE, "Original findings:\n" + findings
                    + "\nFix applied: " + describeFix(fix)
                    + "\nCustomer health under the same fault after that fix: " + r.verified
                    + "\nCurrent checkout config: " + tools.call("get_config", Map.of()) + guidance, Diagnosis.class), citable);
            timeline.emit("step", "Refined fix", refined.rootCause(), refined);
            r.proposals.add(refined.fix());
            if (sameChanges(refined.fix(), fix)) {
                timeline.emit("warning", "No better fix proposed", "The refined fix repeats the first one, so it is not applied again. "
                        + "A human should take it from here.", null);
                r.outcome = "fix not contained; no better fix proposed";
                return;
            }
            fix = refined.fix();
        }
    }

    static boolean sameChanges(List<FixStep> a, List<FixStep> b) {
        return a.stream().map(s -> s.key() + "=" + s.value()).sorted().toList()
                .equals(b.stream().map(s -> s.key() + "=" + s.value()).sorted().toList());
    }

    /** One fix round: approval, config changes, fault (re)injection if needed, verification. False if declined. */
    private boolean applyAndVerify(GameDayRecord r, List<FixStep> fix, int round) {
        boolean faultStillActive = activeFaultId() != null;
        // A bad deploy's fix is the rollback itself: re-injecting it would just turn the broken flag back on.
        boolean reinject = r.plan != null && !faultStillActive && !"bad_flag".equals(r.plan.faultType());
        String verifyNote = reinject ? " The fault has already ended, so the same fault will be injected again to verify the fix." : "";
        String title = round == 1 ? "Apply this fix?" : "Apply the refined fix?";
        if (!approvals.request(title, describeFix(fix) + verifyNote, fix)) {
            r.outcome = round == 1 ? "fix declined" : "refined fix declined";
            return false;
        }
        for (FixStep step : fix) {
            checkCancelled();
            String result = tools.call("set_config", Map.of("key", step.key(), "value", step.value()));
            timeline.emit("result", "set_config " + step.key() + " = " + step.value(), result, step);
            r.appliedFixes.add(step);
        }
        r.fixApplied = true;
        if (reinject) {
            try {
                r.faultId = inject(r.plan);
            } catch (RuntimeException e) {
                timeline.emit("warning", "Could not re-inject the fault to verify", e.getMessage(), null);
                r.outcome = "fix applied but not verified: " + e.getMessage();
                return false;
            }
        }
        observe(props.verifySeconds(), "Verifying the fix");
        r.verified = measure("Customer health after the fix");
        r.pendingShare = pendingShare();
        r.fixWorked = contained(r.verified);
        String health = "error rate " + pct(r.verified.path("error_rate").asDouble()) + ", p95 " + r.verified.path("p95_latency_ms").asLong() + " ms";
        String verdict;
        if (!r.fixWorked) {
            verdict = "Fix did not contain the impact";
        } else if (r.pendingShare > 0.5) {
            verdict = "Impact contained in degraded mode";
            health += ". " + pct(r.pendingShare) + " of orders were accepted as pending (not charged yet): customers are fine, "
                    + "but the dependency is still effectively down for checkout.";
        } else {
            verdict = "Fix verified";
        }
        timeline.emit("step", verdict, health, r.verified);
        return true;
    }

    /** Share of orders stored as "pending" (circuit-breaker fallback) over the last 30 s. */
    private double pendingShare() {
        double pending = 0;
        double total = 0;
        for (JsonNode s : tools.callJson("query_metric", Map.of("name", "order_outcomes_rps", "window", "30s"))) {
            double v = s.path("value").asDouble();
            total += v;
            if (s.path("labels").asString().contains("pending")) {
                pending += v;
            }
        }
        return total == 0 ? 0 : pending / total;
    }

    // ── steps ──────────────────────────────────────────────────────────────

    private JsonNode measure(String title) {
        JsonNode s = tools.callJson("get_steady_state", Map.of());
        timeline.emit("result", title, "error rate " + pct(s.path("error_rate").asDouble()) + ", p95 " + s.path("p95_latency_ms").asLong()
                + " ms, " + s.path("throughput_rps").asDouble() + " req/s", s);
        return s;
    }

    private String inject(ExperimentPlan p) {
        Map<String, Object> args = new LinkedHashMap<>();
        String tool;
        switch (p.faultType()) {
            case "latency" -> {
                tool = "inject_latency";
                args.put("target", p.target());
                args.put("latency_ms", p.latencyMs());
            }
            case "outage" -> {
                tool = "inject_outage";
                args.put("target", p.target());
            }
            case "connection_reset" -> {
                tool = "inject_connection_reset";
                args.put("target", p.target());
            }
            case "bad_flag" -> {
                tool = "inject_bad_flag";
                args.put("flag", p.target());
            }
            default -> throw new IllegalStateException("unknown fault type " + p.faultType());
        }
        args.put("duration_seconds", p.durationSeconds());
        args.put("abort_error_rate", p.abortErrorRate());
        JsonNode fault = tools.callJson(tool, args);
        String id = fault.path("id").asString();
        timeline.emit("result", "Fault " + id + " injected", p.faultType() + " on " + p.target() + ", expires " + fault.path("expiresAt").asString(), fault);
        return id;
    }

    private void observe(int seconds, String title) {
        timeline.emit("step", title, seconds + " seconds", Map.of("seconds", seconds));
        long until = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < until) {
            checkCancelled();
            sleep(500);
        }
    }

    private void cleanUp(GameDayRecord r) {
        String active = activeFaultId();
        if (active != null) {
            tools.call("remove_fault", Map.of("fault_id", active));
            timeline.emit("result", "Fault " + active + " removed", "The dependency is back to normal.", null);
        } else if (r.faultId != null) {
            JsonNode faults = tools.callJson("list_faults", Map.of());
            for (JsonNode f : faults.path("history")) {
                if (r.faultId.equals(f.path("id").asString())) {
                    r.faultEnd = f.path("status").asString() + ": " + f.path("endReason").asString();
                    timeline.emit("warning", "Fault " + r.faultId + " already ended", r.faultEnd, f);
                }
            }
        }
        observe(35, "Letting the system recover");
    }

    private String activeFaultId() {
        JsonNode active = tools.callJson("list_faults", Map.of()).path("active");
        return active.isObject() ? active.path("id").asString() : null;
    }

    // ── model calls ────────────────────────────────────────────────────────

    /** Runs one model call and records its token usage and duration under {@code step}. */
    private String complete(GameDayRecord r, String step, ChatClient.ChatClientRequestSpec spec) {
        long start = System.nanoTime();
        ChatResponse response = spec.call().chatResponse();
        long ms = (System.nanoTime() - start) / 1_000_000;
        if (response == null || response.getResult() == null) {
            r.usage.add(step, 0, 0, ms);
            return "";
        }
        Usage usage = response.getMetadata().getUsage();
        r.usage.add(step, usage.getPromptTokens(), usage.getCompletionTokens(), ms);
        return response.getResult().getOutput().getText();
    }

    private static final Map<String, String> DEFAULTS = Map.of("payments.timeout-ms", "10000", "payments.circuit-breaker.enabled", "false",
            "payments.retries", "0", "flags.pricing-v2", "false");

    private Map<String, String> settings() {
        JsonNode config = tools.callJson("get_config", Map.of());
        Map<String, String> out = new java.util.LinkedHashMap<>();
        FIX_KEYS.forEach(k -> out.put(k, config.path(k).asString()));
        return out;
    }

    /** Settings left over from an earlier run change how the system responds; say so before experimenting. */
    private void warnIfSettingsChanged() {
        JsonNode config = tools.callJson("get_config", Map.of());
        List<String> changed = new ArrayList<>();
        DEFAULTS.forEach((k, v) -> {
            if (!v.equals(config.path(k).asString())) {
                changed.add(k + " = " + config.path(k).asString() + " (default " + v + ")");
            }
        });
        if (!changed.isEmpty()) {
            timeline.emit("warning", "Settings differ from the defaults", String.join("; ", changed)
                    + ". Results reflect these settings; tick \"Start from a clean shop\" for a clean run.", Map.of("changed", changed));
        }
    }

    private <T> T structured(GameDayRecord r, String step, String system, String user, Class<T> type) {
        BeanOutputConverter<T> converter = new BeanOutputConverter<>(type);
        RuntimeException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            String content = complete(r, step, chat.prompt().system(system).user(user + "\n\n" + converter.getFormat())
                    .options(OllamaChatOptions.builder().temperature(0.0).disableThinking().format(converter.getJsonSchemaMap())));
            try {
                return converter.convert(clean(content));
            } catch (RuntimeException e) {
                last = e;
                timeline.emit("warning", "Model output was not valid JSON", "Retrying once.", null);
            }
        }
        throw new IllegalStateException("model did not return a valid " + type.getSimpleName(), last);
    }

    /** Reasoning models may prepend a scratchpad; keep only the answer. */
    static String clean(String content) {
        if (content == null) {
            return "";
        }
        int end = content.lastIndexOf("</think>");
        return (end >= 0 ? content.substring(end + "</think>".length()) : content).replace("<think>", "").strip();
    }

    private String summary(GameDayRecord r) {
        try {
            return clean(complete(r, "summary", chat.prompt().system(Prompts.SUMMARY).user(r.toFacts())
                    .options(OllamaChatOptions.builder().temperature(0.0).disableThinking())));
        } catch (RuntimeException e) {
            return "Summary unavailable: " + e.getMessage();
        }
    }

    // ── validation ─────────────────────────────────────────────────────────

    static ExperimentPlan validate(ExperimentPlan p) {
        if (!Models.FAULT_TYPES.contains(p.faultType())) {
            throw new IllegalStateException("plan has unknown fault type '" + p.faultType() + "'");
        }
        String target = "bad_flag".equals(p.faultType()) ? "pricing-v2" : p.target();
        if (!"bad_flag".equals(p.faultType()) && !List.of("payments", "postgres").contains(target)) {
            throw new IllegalStateException("plan targets '" + target + "', which is not payments or postgres");
        }
        Integer latency = "latency".equals(p.faultType()) ? clamp(p.latencyMs() == null ? 2000 : p.latencyMs(), 50, 5000) : null;
        int duration = clamp(p.durationSeconds(), 120, 240);
        double abort = Math.min(0.5, Math.max(0.1, p.abortErrorRate()));
        return new ExperimentPlan(p.hypothesis(), p.faultType(), target, latency, duration, abort, p.successCriteria());
    }

    /**
     * Retrieves runbook and incident excerpts for the evidence and findings. Returns the prompt
     * block (empty when runbooks are off or unavailable) and records the hits on the run.
     */
    private String retrieveRunbooks(GameDayRecord r, String findings, String pack) {
        if (!r.useRunbooks) {
            timeline.emit("step", "Runbooks off", "This run diagnoses without the knowledge base (baseline).", null);
            return "";
        }
        if (!knowledge.ready()) {
            timeline.emit("warning", "Runbooks unavailable", knowledge.status(), null);
            return "";
        }
        int logs = pack.indexOf("checkout log lines");
        String query = findings + "\n" + (logs >= 0 ? pack.substring(logs) : "");
        List<KnowledgeBase.Hit> hits = knowledge.withFixSections(knowledge.search(query, props.ragTopK()), 2);
        r.runbooks = hits;
        timeline.emit("step", "Runbooks retrieved", hits.stream().map(h -> h.id() + (h.vectorRank() == null && h.keywordRank() == null
                ? "  (added: the runbook's fix section)" : "  (score " + h.score() + ")")).collect(Collectors.joining("\n")),
                Map.of("hits", hits.stream().map(h -> Map.of("id", h.id(), "score", h.score())).toList()));
        StringBuilder block = new StringBuilder("\n\nRunbook excerpts (the team's approved guidance):\n");
        for (KnowledgeBase.Hit h : hits) {
            block.append("\n[").append(h.id()).append("]\n").append(h.text()).append('\n');
        }
        return block.toString();
    }

    static Diagnosis sanitize(Diagnosis d, Set<String> citable) {
        List<String> citations = d.citations() == null ? List.of()
                : d.citations().stream().filter(c -> c != null && citable.contains(c.strip())).map(String::strip).distinct().toList();
        String category = Models.CATEGORIES.contains(d.category()) ? d.category() : "no_fault";
        List<FixStep> fix = new ArrayList<>();
        for (FixStep s : d.fix() == null ? List.<FixStep>of() : d.fix()) {
            if (s != null && FIX_KEYS.contains(s.key()) && s.value() != null) {
                fix.add(s);
            }
        }
        if ("no_fault".equals(category)) {
            fix.clear();
        }
        return new Diagnosis(d.customerImpact(), d.rootCause(), category, d.evidence() == null ? List.of() : d.evidence(), fix,
                d.confidence() == null ? "low" : d.confidence(), citations);
    }

    static boolean contained(JsonNode s) {
        return s.path("error_rate").asDouble() < 0.05 && s.path("p95_latency_ms").asLong() < 1000;
    }

    static String describe(ExperimentPlan p) {
        String what = switch (p.faultType()) {
            case "latency" -> p.latencyMs() + " ms latency on " + p.target();
            case "outage" -> "outage of " + p.target();
            case "connection_reset" -> "connection resets to " + p.target();
            default -> "turn on feature flag " + p.target();
        };
        return "Inject " + what + " for " + p.durationSeconds() + " s. Abort automatically above " + pct(p.abortErrorRate())
                + " customer errors. Hypothesis: " + p.hypothesis();
    }

    static String describeFix(List<FixStep> fix) {
        StringBuilder sb = new StringBuilder();
        for (FixStep s : fix) {
            sb.append("Set ").append(s.key()).append(" = ").append(s.value()).append(" (").append(s.reason()).append("). ");
        }
        return sb.toString().trim();
    }

    static String pct(double v) {
        return Math.round(v * 1000) / 10.0 + "%";
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private void checkCancelled() {
        if (cancelled) {
            throw new CancellationException();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        }
    }
}
