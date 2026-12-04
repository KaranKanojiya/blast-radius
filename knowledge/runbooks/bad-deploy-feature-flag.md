# Runbook: bad deploy or feature flag

## Symptoms

- Error rate jumps right after a configuration or flag change, while latency stays flat.
- HTTP 500 from checkout; dependencies (payments, database) look healthy.
- Logs: `Checkout failed: unexpected error [java.lang.NullPointerException …]` or another exception from application code.
- `recent_changes` shows a flag flipped shortly before the errors started, for example `flags.pricing-v2: false -> true`.

## Why it hurts customers

New code behind the flag throws on every order it handles. The dependencies are fine; the bug is ours.

## Fix

1. Roll back the change: set `flags.pricing-v2 = false` (or revert whichever flag changed).
2. Do not change timeouts, retries or the circuit breaker; the dependencies are not the problem.

## Verify

Error rate back below 2% within a minute of the rollback. Unlike infrastructure faults, there is no need to verify "under the fault": the rollback removes the cause.

## Follow-up

Ship the fix behind the flag, test it with a small share of traffic, and alert on 5xx rate per flag change.
