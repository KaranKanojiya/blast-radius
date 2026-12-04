# Runbook: dependency outage (payments unreachable)

## Symptoms

- Error rate jumps immediately, latency stays low: failures are fast.
- `payments_client_outcomes_rps` shows `outcome=error`; checkout returns HTTP 502.
- Logs: `Payments call failed for order …: java.net.ConnectException` and `Checkout failed: payments call failed: ConnectException`.

## Why it hurts customers

Every checkout needs a successful charge. With payments refusing connections, every order fails, no matter how fast.

## Fix

1. Set `payments.circuit-breaker.enabled = true`. Orders are accepted as `pending` instead of failing; the breaker stops checkout from hammering a dead dependency.
2. Leave `payments.timeout-ms` as it is: connections are refused instantly, so the timeout is not the problem.
3. **Do not add retries.** Retrying a refused connection just fails three times instead of once.

## Verify

Error rate back below 5%. Nearly 100% of orders will be `pending` until payments returns: degraded mode. Track the pending backlog; it must be charged when payments recovers.

## Escalate

The real fix is restoring payments. Page the payments team; the circuit breaker only protects customers in the meantime.
