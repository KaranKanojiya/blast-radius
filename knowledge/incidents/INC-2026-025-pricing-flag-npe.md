# INC-2026-025: pricing-v2 flag caused NullPointerExceptions

## Summary

Turning on `flags.pricing-v2` for all traffic made about 40% of checkouts fail with HTTP 500. Latency was unchanged.

## Signals

Logs: `Checkout failed: unexpected error [java.lang.NullPointerException]` from the pricing code. `recent_changes` showed `flags.pricing-v2: false -> true` one minute before the errors started. Payments and database metrics were healthy.

## What fixed it

Turning the flag off (`flags.pricing-v2 = false`). Errors stopped within 30 s. The new pricing path read a discount table that had not been populated.

## Lessons

Errors with flat latency right after a change point at the change. Roll back first, investigate second; do not touch dependency settings.
