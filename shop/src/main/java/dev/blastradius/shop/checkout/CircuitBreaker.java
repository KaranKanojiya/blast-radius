package dev.blastradius.shop.checkout;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * A minimal circuit breaker: after {@code threshold} consecutive failures it opens for
 * {@code openFor}, short-circuiting calls; then one trial call decides whether it closes.
 */
final class CircuitBreaker {

    enum State { CLOSED, OPEN, HALF_OPEN }

    private final int threshold;
    private final Duration openFor;
    private final Clock clock;
    private int failures;
    private Instant openedAt;
    private State state = State.CLOSED;

    CircuitBreaker(int threshold, Duration openFor, Clock clock) {
        this.threshold = threshold;
        this.openFor = openFor;
        this.clock = clock;
    }

    synchronized boolean allowRequest() {
        if (state == State.OPEN && Duration.between(openedAt, clock.instant()).compareTo(openFor) >= 0) {
            state = State.HALF_OPEN;
        }
        return state != State.OPEN;
    }

    synchronized void onSuccess() {
        failures = 0;
        state = State.CLOSED;
    }

    synchronized void onFailure() {
        failures++;
        if (state == State.HALF_OPEN || failures >= threshold) {
            state = State.OPEN;
            openedAt = clock.instant();
        }
    }

    synchronized State state() {
        return state;
    }

    synchronized void reset() {
        failures = 0;
        state = State.CLOSED;
    }
}
