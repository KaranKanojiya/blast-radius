# INC-2026-007: retries made a payments slowdown worse

## Summary

During a payments slowdown (calls taking about 2 s), an engineer set `payments.retries = 3` "to get more orders through". Error rate went from 30% to 70% within two minutes.

## What happened

Each checkout request now waited up to four times for a slow call: up to 8 s per request, far beyond the customer's 3 s timeout. Threads stayed busy even longer, so more customers queued and failed.

## What fixed it

Setting `payments.retries` back to 0, then a 600 ms timeout and the circuit breaker, as in INC-2026-003.

## Lessons

Retries help transient connection errors, never latency. For a slow dependency: short timeout, circuit breaker, no retries. Check timeout × (retries + 1) against the 3 s customer timeout before changing either.
