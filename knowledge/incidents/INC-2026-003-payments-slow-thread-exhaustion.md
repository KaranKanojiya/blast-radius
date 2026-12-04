# INC-2026-003: checkout errors when the payment provider slowed down

## Summary

The payment provider's response time rose from 40 ms to about 2.5 s for 25 minutes. Checkout's error rate reached 45% and p95 latency hit the customer timeout of 3 s.

## Timeline

- 14:02 `Slow payments call` warnings start; p95 climbs to 2.8 s.
- 14:04 all 40 checkout threads busy; customers start timing out.
- 14:11 on-call sets `payments.timeout-ms` to 800 and enables the circuit breaker.
- 14:12 error rate below 1%; orders stored as `pending` until the provider recovered at 14:27.

## Root cause

A slow dependency combined with a 10 s payments timeout: each slow call held a checkout thread, and 25 requests per second outran 40 threads.

## What fixed it

A short timeout (800 ms, well below the 2.5 s calls) plus the circuit breaker with the pending-order fallback.

## Lessons

Fail fast. A timeout must be shorter than the slow calls, and the breaker turns an outage into degraded mode.
