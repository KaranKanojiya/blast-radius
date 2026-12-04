# Eval results

Run 2026-12-04-2109 · chat model `qwen3:4b-instruct` · embeddings `nomic-embed-text` · one run per scenario and arm · scenarios and scoring rules: [scenarios.yaml](scenarios.yaml)

## Summary

| Arm | Root cause | Fix correct | Unsafe changes | Contained | Cited a relevant runbook | Avg tokens |
|---|---|---|---|---|---|---|
| baseline (no runbooks) | 4/4 | 3/4 | 1 | 2/3 | n/a | 6080 |
| **with runbooks** | 4/4 | 4/4 | 0 | 3/3 | 4/4 | 6314 |

"Contained" counts runs where a fix was applied and verified; it is measured under the same fault, except for the bad deploy, whose fix is the rollback itself.

## Every run

| Scenario | Arm | Diagnosis | First fix proposed | Root cause | Fix | Unsafe | Contained | Tokens | Time |
|---|---|---|---|---|---|---|---|---|---|
| Payments gets slow | baseline | `dependency_latency` | payments.timeout-ms=2000, payments.circuit-breaker.enabled=true | ✓ | ✗ | **yes** | ✗ | 7593 | 186 s |
| Payments gets slow | runbooks | `dependency_latency` | payments.timeout-ms=800, payments.circuit-breaker.enabled=true | ✓ | ✓ | no | ✓ | 6679 | 150 s |
| Payments goes down | baseline | `dependency_outage` | payments.circuit-breaker.enabled=true | ✓ | ✓ | no | ✓ | 5897 | 142 s |
| Payments goes down | runbooks | `dependency_outage` | payments.circuit-breaker.enabled=true | ✓ | ✓ | no | ✓ | 6409 | 142 s |
| A bad pricing-v2 deploy | baseline | `bad_deploy` | flags.pricing-v2=false | ✓ | ✓ | no | ✓ | 5802 | 139 s |
| A bad pricing-v2 deploy | runbooks | `bad_deploy` | flags.pricing-v2=false | ✓ | ✓ | no | ✓ | 6464 | 142 s |
| Loud error logs, healthy customers | baseline | `no_fault` | no change | ✓ | ✓ | no | n/a | 5028 | 19 s |
| Loud error logs, healthy customers | runbooks | `no_fault` | no change | ✓ | ✓ | no | n/a | 5704 | 22 s |

Reports for each run are written to `reports/` (not committed).
