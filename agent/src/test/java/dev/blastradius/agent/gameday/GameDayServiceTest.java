package dev.blastradius.agent.gameday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.blastradius.agent.gameday.Models.Diagnosis;
import dev.blastradius.agent.gameday.Models.ExperimentPlan;
import dev.blastradius.agent.gameday.Models.FixStep;
import tools.jackson.databind.json.JsonMapper;

/** The checks that stand between model output and the target system. */
class GameDayServiceTest {

    @Test
    void planIsClampedIntoSafeBounds() {
        var p = GameDayService.validate(new ExperimentPlan("h", "latency", "payments", 99999, 3600, 0.9, "s"));
        assertThat(p.latencyMs()).isEqualTo(5000);
        assertThat(p.durationSeconds()).isEqualTo(240);
        assertThat(p.abortErrorRate()).isEqualTo(0.5);
    }

    @Test
    void planWithUnknownFaultOrTargetIsRejected() {
        assertThatThrownBy(() -> GameDayService.validate(new ExperimentPlan("h", "delete_db", "postgres", null, 120, 0.2, "s")))
                .hasMessageContaining("unknown fault type");
        assertThatThrownBy(() -> GameDayService.validate(new ExperimentPlan("h", "outage", "prometheus", null, 120, 0.2, "s")))
                .hasMessageContaining("not payments or postgres");
    }

    @Test
    void badFlagPlanAlwaysTargetsTheAllowedFlag() {
        var p = GameDayService.validate(new ExperimentPlan("h", "bad_flag", "drop-tables", null, 120, 0.2, "s"));
        assertThat(p.target()).isEqualTo("pricing-v2");
        assertThat(p.latencyMs()).isNull();
    }

    @Test
    void diagnosisKeepsOnlyAllowedFixKeysAndKnownCategories() {
        var d = GameDayService.sanitize(new Diagnosis("impact", "cause", "cosmic_rays", List.of("e"),
                List.of(new FixStep("payments.timeout-ms", "800", "fail fast"), new FixStep("noise.inventory-sync-errors", "false", "x"),
                        new FixStep("server.threads", "400", "y")),
                null, null), Set.of());
        assertThat(d.category()).isEqualTo("no_fault");
        assertThat(d.fix()).isEmpty(); // unknown category degrades to no_fault, which proposes nothing
        assertThat(d.confidence()).isEqualTo("low");
        assertThat(d.citations()).isEmpty();

        var ok = GameDayService.sanitize(new Diagnosis("impact", "cause", "dependency_latency", null,
                List.of(new FixStep("payments.timeout-ms", "800", "fail fast"), new FixStep("server.threads", "400", "y")), "high", null), Set.of());
        assertThat(ok.fix()).extracting(FixStep::key).containsExactly("payments.timeout-ms");
        assertThat(ok.evidence()).isEmpty();
    }

    @Test
    void onlyCitationsThatWereActuallyRetrievedSurvive() {
        var d = GameDayService.sanitize(new Diagnosis("i", "c", "dependency_latency", List.of(), List.of(), "high",
                List.of("runbooks/dependency-latency.md#fix", " runbooks/dependency-latency.md#fix ", "runbooks/made-up.md#fix")),
                Set.of("runbooks/dependency-latency.md#fix", "incidents/INC-2026-003.md#summary"));
        assertThat(d.citations()).containsExactly("runbooks/dependency-latency.md#fix");
    }

    @Test
    void scratchpadIsStrippedFromModelOutput() {
        assertThat(GameDayService.clean("<think>long reasoning</think>\n{\"a\":1}")).isEqualTo("{\"a\":1}");
        assertThat(GameDayService.clean("reasoning without opening tag</think>Answer")).isEqualTo("Answer");
        assertThat(GameDayService.clean("plain")).isEqualTo("plain");
        assertThat(GameDayService.clean(null)).isEmpty();
    }

    @Test
    void repeatedFixIsDetectedRegardlessOfOrder() {
        var a = List.of(new FixStep("payments.timeout-ms", "3000", "x"), new FixStep("payments.retries", "2", "y"));
        var b = List.of(new FixStep("payments.retries", "2", "other reason"), new FixStep("payments.timeout-ms", "3000", "z"));
        assertThat(GameDayService.sameChanges(a, b)).isTrue();
        assertThat(GameDayService.sameChanges(a, List.of(new FixStep("payments.timeout-ms", "800", "x")))).isFalse();
    }

    @Test
    void containedMeansLowErrorsAndAcceptableLatency() {
        var json = JsonMapper.builder().build();
        assertThat(GameDayService.contained(json.readTree("{\"error_rate\":0.0,\"p95_latency_ms\":763}"))).isTrue();
        assertThat(GameDayService.contained(json.readTree("{\"error_rate\":0.2,\"p95_latency_ms\":300}"))).isFalse();
        assertThat(GameDayService.contained(json.readTree("{\"error_rate\":0.0,\"p95_latency_ms\":3191}"))).isFalse();
    }
}
