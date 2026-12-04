# INC-2026-028: a page for log errors with no customer impact

## Summary

An alert on checkout `ERROR` log volume paged on-call at 03:10. The errors were `inventory-sync: catalog returned 404 for retired SKU legacy-…`. Customer error rate stayed at 0.1% and p95 latency at 50 ms throughout.

## What happened

The catalog team retired the `legacy-*` SKUs; the background inventory-sync job kept requesting them every few seconds and logged an error each time. Checkout requests were never involved.

## Resolution

No change to checkout. The alert was moved from log volume to customer error rate, and the sync job now skips retired SKUs.

## Lessons

Check customer metrics before acting on logs. Loud logs from a background job are not an incident when customers are healthy.
