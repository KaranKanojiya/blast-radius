# INC-2026-019: connection resets after a load balancer change

## Summary

After a network change, about 30% of connections between checkout and payments were reset mid-request. Error rate hovered between 20% and 35%; successful requests had normal latency.

## Signals

Logs: `java.io.IOException: Connection reset`. `payments_client_outcomes_rps` showed a mix of `ok` and `error`. Payments' own metrics were healthy.

## What fixed it

`payments.retries = 2` with the existing backoff. A retry on a fresh connection almost always succeeded; error rate fell below 1% and orders stayed `approved`. The timeout was already short (800 ms), so 800 ms × 3 stayed under the 3 s customer limit.

## Lessons

Transient, partial failures with normal latency are what retries are for. The network team reverted the change the next day.
