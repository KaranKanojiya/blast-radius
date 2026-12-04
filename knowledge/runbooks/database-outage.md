# Runbook: database outage

## Symptoms

- Error rate near 100%, latency low or capped at 2 s.
- Logs: `Checkout failed: database error: org.postgresql.util.PSQLException: Connection to toxiproxy:15432 refused` or `Connection is not available`.
- Health of payments is normal.

## Why it hurts customers

Checkout cannot store orders without Postgres. There is no fallback store, so every order fails.

## Fix

**No checkout setting fixes this.** Do not change payments settings or flags: they are unrelated. Propose no configuration change.

1. Restore the database (remove the injected fault, or fail over in a real incident).
2. Page the database team.
3. Follow-up: decide whether checkout should queue orders when the database is down; today it cannot.

## Verify

Error rate back to normal and `db_pool_active` recovering once the database accepts connections.
