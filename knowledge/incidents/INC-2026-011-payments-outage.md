# INC-2026-011: payments outage after a provider certificate expired

## Summary

The payment provider refused connections for 40 minutes. Every checkout failed instantly with HTTP 502.

## Signals

Error rate 100% within seconds; latency stayed around 40 ms; logs full of `java.net.ConnectException`.

## What fixed it

Enabling `payments.circuit-breaker.enabled`. Customers saw their orders accepted as `pending`; 3,100 pending orders were charged after the provider fixed its certificate. Retries were tried first and did nothing: a refused connection fails again immediately.

## Lessons

For an outage the breaker and fallback are the mitigation; the timeout is irrelevant because failures are already fast. Track the pending backlog and reconcile it afterwards.
