# INC-2026-031: database failover took checkout down for six minutes

## Summary

The primary Postgres host failed and the replica took six minutes to be promoted. Every checkout failed with HTTP 503.

## Signals

Error rate near 100%, logs showing `Connection refused` to the database, `db_pool_active` dropping to 0, payments healthy.

## What happened during the response

Someone enabled the payments circuit breaker "to protect checkout". It had no effect: payments was healthy and the breaker only covers payments calls.

## What fixed it

The failover completing. No checkout setting can work around a missing database.

## Lessons

For a database outage, propose no configuration change: restore the database and escalate. Consider queueing orders during database outages as a design follow-up.
