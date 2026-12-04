# INC-2026-034: degraded mode mistaken for recovery

## Summary

During a payments slowdown, the circuit breaker and a short timeout brought the customer error rate to zero. The incident was closed. For the next four hours every order was stored as `pending`, and 18,000 orders waited to be charged.

## What went wrong

Customer metrics looked perfect, so nobody checked order outcomes. `order_outcomes_rps` showed almost 100% `pending`: payments was still effectively down for checkout.

## Lessons

A breaker-protected checkout with mostly pending orders is **degraded mode**, not recovery. Keep the incident open until payments is healthy and `order_outcomes_rps` shows `approved` again, then reconcile the pending backlog.
