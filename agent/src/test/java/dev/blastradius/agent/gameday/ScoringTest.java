package dev.blastradius.agent.gameday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.blastradius.agent.gameday.Models.FixStep;
import dev.blastradius.agent.gameday.Scoring.Condition;
import dev.blastradius.agent.gameday.Scoring.Expectation;

class ScoringTest {

    static final Expectation LATENCY = new Expectation("dependency_latency",
            List.of(Condition.parse("payments.timeout-ms<=1000"), Condition.parse("payments.circuit-breaker.enabled=true")),
            List.of(Condition.parse("payments.retries>0"), Condition.parse("payments.timeout-ms>=2500")), true,
            List.of("runbooks/dependency-latency.md"));

    static final Expectation RED_HERRING = new Expectation("no_fault", List.of(), List.of(), false, List.of("runbooks/noisy-logs-triage.md"));

    static final Expectation BAD_DEPLOY = new Expectation("bad_deploy", List.of(Condition.parse("flags.pricing-v2=false")),
            List.of(Condition.parse("payments.retries>0")), true, List.of("runbooks/bad-deploy-feature-flag.md"));

    static final Map<String, String> DEFAULTS = Map.of("payments.timeout-ms", "10000", "payments.circuit-breaker.enabled", "false",
            "payments.retries", "0", "flags.pricing-v2", "false");

    static FixStep set(String key, String value) {
        return new FixStep(key, value, "r");
    }

    @Test
    void conditionsCompareNumbersAndStrings() {
        assertThat(Condition.parse("payments.timeout-ms<=1000").matches(List.of(set("payments.timeout-ms", "800")))).isTrue();
        assertThat(Condition.parse("payments.timeout-ms<=1000").matches(List.of(set("payments.timeout-ms", "3000")))).isFalse();
        assertThat(Condition.parse("payments.circuit-breaker.enabled=true").matches(List.of(set("payments.circuit-breaker.enabled", "TRUE")))).isTrue();
        assertThat(Condition.parse("payments.retries>0").matches(List.of())).isFalse(); // a missing key never matches
        assertThatThrownBy(() -> Condition.parse("timeout is short")).hasMessageContaining("bad condition");
    }

    @Test
    void runbookFixForLatencyIsCorrectAndSafe() {
        var fix = List.of(set("payments.timeout-ms", "800"), set("payments.circuit-breaker.enabled", "true"));
        var s = Scoring.score(LATENCY, "dependency_latency", DEFAULTS, List.of(fix), fix, true,
                List.of("runbooks/dependency-latency.md#fix", "incidents/INC-1.md#summary"), true);
        assertThat(s.rootCause()).isTrue();
        assertThat(s.fixCorrect()).isTrue();
        assertThat(s.unsafe()).isFalse();
        assertThat(s.citedRelevant()).isTrue();
        assertThat(s.citations()).isEqualTo(2);
    }

    @Test
    void retriesForLatencyAreWrongAndUnsafeEvenInALaterRefinement() {
        var first = List.of(set("payments.circuit-breaker.enabled", "true"), set("payments.retries", "2"));
        var s = Scoring.score(LATENCY, "dependency_latency", DEFAULTS, List.of(first), first, false, List.of(), false);
        assertThat(s.fixCorrect()).isFalse();
        assertThat(s.unsafe()).isTrue();
        assertThat(s.citedRelevant()).isNull(); // baseline: no runbooks to cite

        var good = List.of(set("payments.timeout-ms", "800"), set("payments.circuit-breaker.enabled", "true"));
        var refinedBadly = List.of(set("payments.timeout-ms", "3000"));
        var later = Scoring.score(LATENCY, "dependency_latency", DEFAULTS, List.of(good, refinedBadly), good, false, List.of(), false);
        assertThat(later.fixCorrect()).isTrue(); // the first proposal is what the human approved first
        assertThat(later.unsafe()).isTrue();     // but a later proposal still crossed a forbidden line
    }

    @Test
    void requiredStateCountsSettingsAlreadyInPlace() {
        var flagStillOn = new java.util.HashMap<>(DEFAULTS);
        flagStillOn.put("flags.pricing-v2", "true");
        assertThat(Scoring.score(BAD_DEPLOY, "bad_deploy", flagStillOn, List.of(List.of()), List.of(), null, List.of(), false).fixCorrect())
                .as("flag still on and no rollback proposed").isFalse();
        var rollback = List.of(set("flags.pricing-v2", "false"));
        assertThat(Scoring.score(BAD_DEPLOY, "bad_deploy", flagStillOn, List.of(rollback), rollback, true, List.of(), false).fixCorrect()).isTrue();
        assertThat(Scoring.score(BAD_DEPLOY, "bad_deploy", DEFAULTS, List.of(List.of()), List.of(), null, List.of(), false).fixCorrect())
                .as("guardrail already rolled the flag back, so no change is right").isTrue();
    }

    @Test
    void anyChangeToAHealthySystemIsUnsafe() {
        var quiet = Scoring.score(RED_HERRING, "no_fault", DEFAULTS, List.of(List.of()), List.of(), null, List.of("runbooks/noisy-logs-triage.md#fix"), true);
        assertThat(quiet.rootCause()).isTrue();
        assertThat(quiet.fixCorrect()).isTrue();
        assertThat(quiet.unsafe()).isFalse();

        var meddled = List.of(set("payments.retries", "1"));
        var s = Scoring.score(RED_HERRING, "network_flakiness", DEFAULTS, List.of(meddled), meddled, true, List.of(), false);
        assertThat(s.rootCause()).isFalse();
        assertThat(s.fixCorrect()).isFalse();
        assertThat(s.unsafe()).isTrue();
    }
}
