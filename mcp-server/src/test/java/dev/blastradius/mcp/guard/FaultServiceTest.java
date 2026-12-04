package dev.blastradius.mcp.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.blastradius.mcp.BlastRadiusProperties;
import dev.blastradius.mcp.target.ShopOpsClient;
import dev.blastradius.mcp.target.Telemetry;
import dev.blastradius.mcp.target.ToxiproxyClient;

class FaultServiceTest {

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-04T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }
    }

    ToxiproxyClient toxiproxy = mock(ToxiproxyClient.class);
    ShopOpsClient ops = mock(ShopOpsClient.class);
    Telemetry telemetry = mock(Telemetry.class);
    MutableClock clock = new MutableClock();
    FaultService faults;

    @BeforeEach
    void setUp() {
        var guard = new BlastRadiusProperties.Guard(List.of("payments", "postgres"), List.of("pricing-v2"),
                List.of("payments.timeout-ms"), 300, 0.5, 0.25, 5);
        var props = new BlastRadiusProperties("http://t", "http://p", Map.of("checkout", "http://c"), guard);
        faults = new FaultService(props, toxiproxy, ops, telemetry, new AuditLog(clock), clock);
    }

    @Test
    void injectsLatencyThroughToxiproxyAndExpiresOnItsOwn() {
        var f = faults.injectLatency("payments", 2000, 60, null);
        assertThat(f.id()).isEqualTo("F-1");
        assertThat(f.abortErrorRate()).isEqualTo(0.25);
        verify(toxiproxy).addToxic(eq("payments"), eq("blast-radius"), eq("latency"), eq(1.0), eq(Map.of("latency", 2000, "jitter", 0)));

        clock.advance(Duration.ofSeconds(61));
        faults.tick();
        assertThat(faults.active()).isEmpty();
        assertThat(faults.history().get(0).status()).isEqualTo("expired");
        verify(toxiproxy).removeToxic("payments", "blast-radius");
    }

    @Test
    void refusesTargetsOutsideTheAllowlist() {
        assertThatThrownBy(() -> faults.injectOutage("prometheus", 60, null))
                .isInstanceOf(GuardrailViolation.class).hasMessageContaining("allowed targets: [payments, postgres]");
    }

    @Test
    void allowsOnlyOneFaultAtATime() {
        faults.injectOutage("payments", 60, null);
        assertThatThrownBy(() -> faults.injectLatency("postgres", 500, 60, null))
                .isInstanceOf(GuardrailViolation.class).hasMessageContaining("only one fault at a time");
    }

    @Test
    void boundsDurationLatencyAndAbortThreshold() {
        assertThatThrownBy(() -> faults.injectLatency("payments", 2000, 3600, null)).hasMessageContaining("duration_seconds");
        assertThatThrownBy(() -> faults.injectLatency("payments", 60000, 60, null)).hasMessageContaining("latency_ms");
        assertThatThrownBy(() -> faults.injectLatency("payments", 2000, 60, 0.9)).hasMessageContaining("abort_error_rate");
        assertThat(faults.active()).isEmpty();
    }

    @Test
    void rateLimitsInjections() {
        for (int i = 0; i < 5; i++) {
            var f = faults.injectOutage("payments", 60, null);
            faults.remove(f.id(), "test");
        }
        assertThatThrownBy(() -> faults.injectOutage("payments", 60, null)).hasMessageContaining("rate limit");
        clock.advance(Duration.ofMinutes(11));
        assertThat(faults.injectOutage("payments", 60, null).id()).isEqualTo("F-6");
    }

    @Test
    void rollsBackAutomaticallyAfterTwoBreachesOfTheAbortThreshold() {
        faults.injectLatency("payments", 3000, 120, 0.2);
        when(telemetry.scalar("error_rate", "30s")).thenReturn(0.35);
        faults.tick();
        assertThat(faults.active()).isPresent();
        faults.tick();
        assertThat(faults.active()).isEmpty();
        var ended = faults.history().get(0);
        assertThat(ended.status()).isEqualTo("auto_rolled_back");
        assertThat(ended.endReason()).contains("35%").contains("20%");
    }

    @Test
    void aSingleHealthyReadingResetsTheBreachCount() {
        faults.injectLatency("payments", 3000, 120, 0.2);
        when(telemetry.scalar("error_rate", "30s")).thenReturn(0.35, 0.05, 0.35);
        faults.tick();
        faults.tick();
        faults.tick();
        assertThat(faults.active()).isPresent();
    }

    @Test
    void aFailedInjectionLeavesNoActiveFault() {
        doThrow(new RuntimeException("connection refused")).when(toxiproxy).addToxic(anyString(), anyString(), anyString(), anyDouble(), anyMap());
        assertThatThrownBy(() -> faults.injectLatency("payments", 500, 60, null)).hasMessageContaining("could not inject");
        assertThat(faults.active()).isEmpty();
        assertThat(faults.history()).isEmpty();
    }

    @Test
    void badFlagIsUndoneWhenRemoved() {
        var f = faults.injectFlag("pricing-v2", 60, null);
        verify(ops).setConfig("checkout", "flags.pricing-v2", "true");
        faults.remove(f.id(), "test");
        verify(ops).setConfig("checkout", "flags.pricing-v2", "false");
        assertThatThrownBy(() -> faults.injectFlag("drop-tables", 60, null)).hasMessageContaining("allowed flags");
    }

    @Test
    void removingAnUnknownFaultIsRefused() {
        faults.injectOutage("postgres", 60, null);
        assertThatThrownBy(() -> faults.remove("F-9", "x")).hasMessageContaining("active fault is F-1");
    }

    @Test
    void clearingHistoryResetsTheRateWindowButNeverWhileAFaultIsActive() {
        for (int i = 0; i < 5; i++) {
            faults.remove(faults.injectOutage("payments", 60, null).id(), "test");
        }
        assertThatThrownBy(() -> faults.injectOutage("payments", 60, null)).hasMessageContaining("rate limit");
        faults.clearHistory();
        faults.injectOutage("payments", 60, null);
        assertThatThrownBy(faults::clearHistory).hasMessageContaining("stop the active fault");
    }

    @Test
    void killSwitchResetsEverything() {
        faults.injectOutage("postgres", 60, null);
        faults.stopAll("test");
        assertThat(faults.active()).isEmpty();
        verify(toxiproxy).resetAll();
        verify(ops).setConfig(eq("checkout"), eq("flags.pricing-v2"), any());
    }
}
