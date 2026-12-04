# Reference: checkout resilience settings

## payments.timeout-ms

How long checkout waits for one payments call. Default 10,000 ms. Range 100-30,000. A timeout only helps when it is clearly shorter than the slow calls; for a dependency that normally answers in under 50 ms, 500-800 ms is a safe value during a latency incident.

## payments.circuit-breaker.enabled

Default false. When true: after 5 consecutive payments failures the breaker opens for 10 s and checkout stops calling payments; one trial call then decides whether it closes. While payments is failing, orders are stored as `pending` (accepted, charged later) instead of returning an error. This turns a payments problem into degraded mode for customers.

## payments.retries

Default 0, range 0-3. Backoff 100 ms, 200 ms, 400 ms. Use for transient connection errors (resets). Never for latency or outages: retrying a slow call multiplies the wait, and retrying a refused connection just fails again.

Rule of thumb: timeout × (retries + 1) must stay below the customer timeout of 3,000 ms.

## flags.pricing-v2

Default false. Turns on the new pricing path. If errors start right after it is turned on, turn it off.

## What these settings cannot fix

Database problems (slow queries, pool exhaustion, outage). None of the settings above touch the database.
