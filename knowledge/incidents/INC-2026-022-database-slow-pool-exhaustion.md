# INC-2026-022: slow database queries exhausted the connection pool

## Summary

After an index was dropped by mistake, order inserts slowed to about 600 ms. The 10-connection pool filled up and checkout returned HTTP 503 to about half the customers.

## Signals

`db_pool_pending` climbed to 30+, `db_pool_timeouts_rps` above zero, logs showed `HikariPool-1 - Connection is not available, request timed out after 2000ms`. Payments latency was normal.

## What happened during the response

The on-call engineer first changed `payments.timeout-ms` and enabled the circuit breaker. Neither made any difference: the database, not payments, was the bottleneck, and those settings only affect payments.

## What fixed it

The database team restored the index; the pool drained within a minute.

## Lessons

Read the pool metrics before touching payments settings. For database latency there is no checkout configuration fix; restore the database and escalate.
