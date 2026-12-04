package dev.blastradius.agent.gameday;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.blastradius.agent.gameday.Models.Diagnosis;
import dev.blastradius.agent.gameday.Models.ExperimentPlan;
import dev.blastradius.agent.gameday.Models.FixStep;
import dev.blastradius.agent.knowledge.KnowledgeBase;
import tools.jackson.databind.JsonNode;

/** What happened in one run, collected as it goes, for the report and the evals. */
final class GameDayRecord {

    final String mode;
    final String goal;
    final Instant startedAt = Instant.now();
    final ModelUsage usage = new ModelUsage();
    boolean useRunbooks = true;
    List<KnowledgeBase.Hit> runbooks = List.of();
    /** Every fix the model proposed, in order: the first diagnosis, then any refinement. */
    final List<List<FixStep>> proposals = new ArrayList<>();
    /** Checkout settings when the diagnosis was made: a guardrail may already have rolled the fault back. */
    Map<String, String> configAtDiagnosis = Map.of();
    String report;
    long wallMillis;
    JsonNode baseline;
    ExperimentPlan plan;
    String faultId;
    String faultEnd;
    JsonNode during;
    String evidence;
    String findings;
    Diagnosis diagnosis;
    boolean fixApplied;
    final List<FixStep> appliedFixes = new ArrayList<>();
    JsonNode verified;
    boolean fixWorked;
    double pendingShare;
    JsonNode after;
    String outcome;

    GameDayRecord(String mode, String goal) {
        this.mode = mode;
        this.goal = goal;
    }

    String toFacts() {
        return "Mode: " + mode + "\nGoal: " + goal
                + "\nBaseline: " + baseline
                + "\nPlan: " + plan
                + "\nDuring the fault: " + during
                + "\nFault ended early: " + faultEnd
                + "\nDiagnosis: " + diagnosis
                + "\nFix applied: " + fixApplied + " " + appliedFixes + ", verified health: " + verified + ", contained: " + fixWorked
                + ", share of orders pending (fallback, not charged): " + Math.round(pendingShare * 100) + "%"
                + "\nAfter clean-up: " + after
                + "\nOutcome: " + outcome;
    }
}
