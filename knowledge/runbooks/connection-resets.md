# Runbook: connection resets (flaky network to payments)

## Symptoms

- A partial error rate, typically 10-40%, with normal latency for the requests that succeed.
- Logs: `Payments call failed … java.io.IOException: Connection reset` or `EOF reached while reading`.
- `payments_client_outcomes_rps` shows a mix of `outcome=ok` and `outcome=error`.

## Why it hurts customers

Some connections between checkout and payments are torn down mid-request. Those orders fail even though payments itself is healthy.

## Fix

1. Set `payments.retries = 2`. Retries are the right tool for **transient** connection errors: a second attempt on a new connection usually succeeds. Backoff is 100 ms, then 200 ms.
2. Keep `payments.timeout-ms` short enough that timeout × (retries + 1) stays under the customer's 3,000 ms limit, for example 800 ms × 3 = 2,400 ms.
3. The circuit breaker is optional here; with most calls succeeding it rarely opens.

## Verify

Error rate below 5% under the same fault, latency close to normal. Unlike an outage, orders should be `approved`, not `pending`.
