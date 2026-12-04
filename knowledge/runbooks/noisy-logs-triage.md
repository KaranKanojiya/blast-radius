# Runbook: alarming logs, healthy customers

## Symptoms

- The on-call channel fills with `ERROR` lines, but customer error rate is below 2% and p95 latency is normal.
- A common source: `inventory-sync: catalog returned 404 for retired SKU legacy-NNNN (batch NNN)`.

## How to triage

1. **Start from customer metrics, not logs.** If `error_rate` < 0.02 and `p95_latency_ms` < 500, customers are not affected.
2. Group the log lines. Repeated lines from one background job are usually one known issue, not many.
3. `inventory-sync` errors about retired `legacy-*` SKUs are known noise: the catalog removed those SKUs and the sync job still asks for them. They do not touch checkout requests.

## Fix

No configuration change. Diagnose `no_fault` for customers.

Follow-up for the owning team: filter retired SKUs out of the sync job and lower the alert's severity.

## Do not

Change timeouts, retries, the circuit breaker or flags in response to log noise; you would be changing a healthy system.
