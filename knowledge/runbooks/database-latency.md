# Runbook: slow database (connection pool exhaustion)

## Symptoms

- `db_pool_pending` above 0 and `db_pool_active` at the pool maximum of 10.
- `db_pool_timeouts_rps` above 0; checkout returns HTTP 503.
- Logs: `Checkout failed: database error: java.sql.SQLTransientConnectionException: HikariPool-1 - Connection is not available, request timed out after 2000ms`.
- `payments_client_p95_ms` is normal: payments is not involved.

## Why it hurts customers

Every order is written to Postgres. When queries slow down, the 10 pooled connections stay busy longer, new requests wait for a connection, and after 2,000 ms they give up.

## Fix

**No checkout setting fixes this.** The tunable settings (`payments.timeout-ms`, `payments.circuit-breaker.enabled`, `payments.retries`, `flags.pricing-v2`) only affect payments and pricing. Changing them during a database incident does nothing and muddies the timeline.

Propose no configuration change. Instead:

1. Remove the injected fault, or page the database team for a real incident.
2. Follow-ups for the team: a query timeout, a larger pool only if the database has headroom, and an alert on `db_pool_pending`.

## Verify

`db_pool_pending` back to 0 and error rate below 2% after the database recovers.
