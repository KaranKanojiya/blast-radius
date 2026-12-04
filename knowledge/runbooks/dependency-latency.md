# Runbook: slow dependency (payments latency)

## Symptoms

- Customer p95 latency jumps from tens of milliseconds to seconds; error rate rises shortly after.
- `payments_client_p95_ms` is close to the injected or observed delay.
- Logs show many `Slow payments call: NNNN ms` warnings and, later, `Payments call timed out`.
- `checkout_busy_threads` reaches 40 of 40.

## Why it hurts customers

Checkout has 40 worker threads. Every request waits for payments before it can finish. At 25 requests per second with a 2,000 ms payments call, about 50 requests are in flight at once, more than the 40 threads available. Requests queue, customers hit their own 3,000 ms timeout, and the error rate climbs. The default payments timeout of 10,000 ms means a slow call holds a thread for its full duration.

## Fix

1. Set `payments.timeout-ms` **well below** the slow call: 500-800 ms for a dependency that normally answers in under 50 ms. The timeout must be shorter than the slow calls, otherwise it never fires.
2. Set `payments.circuit-breaker.enabled = true`. After 5 consecutive failures the breaker opens for 10 s and checkout stops calling payments; orders are stored as `pending` and charged later.
3. **Do not add retries** (`payments.retries` stays 0). Each retry repeats the slow wait, multiplying the time a thread is held: 2 retries on a 2,500 ms call can hold a thread for 7.5 s.

## Verify

Under the same fault: error rate below 5% and p95 below 1,000 ms. Expect most orders to be `pending` while payments stays slow; that is degraded mode, not a full recovery.

## Do not

- Raise the timeout "to give payments more time". It holds threads longer.
- Restart checkout. Threads fill up again within seconds.
