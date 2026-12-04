# INC-2026-014: a timeout change that did nothing

## Summary

Payments slowed to about 2.5 s. The first mitigation lowered `payments.timeout-ms` from 10,000 to 3,000. Nothing improved: error rate stayed around 40%.

## Why it did not help

The new timeout (3,000 ms) was still **longer** than the slow calls (2,500 ms), so it never fired. Threads were held exactly as before, and customers still hit their own 3 s limit first.

## What fixed it

Lowering the timeout to 700 ms, below the slow calls, and enabling the circuit breaker. Error rate dropped below 1% within a minute.

## Lessons

When choosing a timeout during a latency incident, compare it with the observed `payments_client_p95_ms`. It has to be clearly below it to make checkout fail fast.
