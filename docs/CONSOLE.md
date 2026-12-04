# Console walkthrough

[Project README](../README.md) · [Glossary](GLOSSARY.md)

The GameDay console is where you run and supervise a GameDay: start it, approve the experiment, watch customers in real time, approve the fix and read the report. This page walks through one complete GameDay with screenshots from a real run.

**On this page:** [Start it](#start-it) · [The layout](#the-layout) · [A GameDay, step by step](#a-gameday-step-by-step) · [Investigate mode](#investigate-mode) · [Stopping and resetting](#stopping-and-resetting) · [Reports](#reports) · [Watching an eval](#watching-an-eval) · [Troubleshooting](#troubleshooting)

## Start it

```bash
brew services start ollama          # or: ollama serve
make start                          # shop (Docker), MCP server, agent
open http://localhost:8080
```

`make status` shows what is running. To watch logs instead, run `make mcp` and `make agent` in two terminals after `make up`. Requirements: [README](../README.md#minimum-system-requirements).

## The layout

![GameDay console](images/console-overview.png)

| Area | Purpose |
|---|---|
| **Status pills** (top right) | `Idle` / `Running`, and the active fault (for example `F-6: bad_flag on checkout`) or "No active fault". |
| **Start** | **GameDay** (the agent plans and injects one fault) or **Investigate** (no fault; diagnose what is happening now), the question, presets, **Start from a clean shop**, and **Use runbooks** (RAG on or off for this run). |
| **Live customer health** | Updates every 3 s: error rate and p95 latency (with trend lines, coloured green/amber/red), throughput, busy checkout threads out of 40, and the shop's current settings. |
| **Safety** | **Stop GameDay** (kill switch) and **Reset shop**. |
| **Reports** | The latest GameDay reports; click one to read it. |
| **Timeline** | Every step of the run, live. |

## A GameDay, step by step

The run below asked *"Would we notice a bad pricing-v2 deploy?"*.

### 1. Start

Pick a preset or type a question, keep **Start from a clean shop** ticked, and press **Start**. A clean start removes leftover faults and restores default settings, then waits 20 s for the metrics to settle. Without it, a settings warning appears if an earlier run left changes behind.

### 2. Approve the experiment

The agent measures the steady state (here 0.0% errors, p95 47 ms, 25 req/s) and proposes one experiment: the fault, its duration, the abort threshold and a hypothesis.

![Experiment plan waiting for approval](images/console-approve-plan.png)

**Nothing changes until you press Approve.** Decline ends the run with outcome "experiment declined". No answer within 10 minutes counts as decline.

### 3. Watch it break

The MCP server injects the fault and the status pill turns red. For 30 s, watch **Live customer health**: in this run the error rate climbed past 40% while latency stayed flat, the signature of a code bug rather than a slow dependency.

The guardrails act on their own: if errors stay above the abort threshold (30% here) on two checks in a row, the MCP server rolls the fault back without waiting for the agent. That happened in this run (`auto_rolled_back: customer error rate 41% exceeded the abort threshold of 30%`).

### 4. Evidence and investigation

The moment the observation window ends, the agent collects a standard evidence pack through the same read-only MCP tools: customer health, payments and order metrics, 5xx rate, database pool, current config, recent config and flag changes, and grouped log lines.

![Evidence pack and the model's own tool calls](images/console-evidence.png)

Note the grouped log line `30x ERROR CheckoutController: Checkout failed: unexpected error [java.lang.NullPointerException]` and the change history showing `flags.pricing-v2: false -> true`. The model then reads the pack and may make up to 3 more read-only tool calls of its own (each shown as a TOOL / RESULT pair).

### 5. Diagnosis, and approving the fix

The model writes short findings. With **Use runbooks** on, a **Runbooks retrieved** step follows: the top 4 excerpts from the runbooks and past incidents for these symptoms, with their fusion scores, for example `runbooks/dependency-latency.md#symptoms` and `incidents/INC-2026-003-payments-slow-thread-exhaustion.md#root-cause`. With it off, the step says "Runbooks off" and the model works from the evidence alone.

Then the structured diagnosis: category, root cause, evidence, confidence and, with runbooks, the excerpts it **cited** (only ids that were actually retrieved are kept).

![Findings, diagnosis and the fix waiting for approval](images/console-diagnosis.png)

Here: `bad_deploy`, "a null pointer exception in the pricing-v2 logic", confidence high, one fix proposed: `flags.pricing-v2 = false`. Again **nothing changes until you approve**. Only these settings can ever be proposed: `payments.timeout-ms`, `payments.circuit-breaker.enabled`, `payments.retries`, `flags.pricing-v2`.

### 6. Verification, clean-up and report

After the fix is applied, the agent re-measures customers. For infrastructure faults (latency, outage, connection resets) it re-injects the same fault first, so the fix is tested under the condition it is meant to survive. For a bad deploy the fix *is* the rollback, so it checks health with the flag off.

![Fix verified, clean-up and the report](images/console-verified.png)

Possible verdicts: **Fix verified**; **Impact contained in degraded mode** (customers are fine but most orders fell back to "pending", so payments is effectively down); or **Fix did not contain the impact**, which triggers one refinement round with a fresh approval.

In this run the guardrail had already rolled the flag back before the diagnosis, so the approved change confirmed that rollback rather than fixing a live problem; the report records both facts.

The run ends with the system's health after recovery, the **model usage** (here 4 calls, 6,142 tokens, 22 s of model time) and a link to the report.

## Investigate mode

Switch to **Investigate** to diagnose whatever is happening right now, with no fault injected and no clean start (resetting would remove the very thing being investigated). The agent collects the same evidence, diagnoses, and proposes a fix only if one would help. Use it after an unexpected alert, or to check whether noisy logs mean real customer impact.

## Stopping and resetting

| Button | What it does |
|---|---|
| **Stop GameDay** | Kill switch: cancels the run, declines any pending approval, and removes every fault immediately (all Toxiproxy faults and the feature flag). |
| **Reset shop** | Restores default settings, clears faults and fault history (which also resets the rate limit). Only when no run is in progress. |

## Reports

Each run writes a Markdown report to `reports/` and lists it under **Reports**. A report contains the experiment, customer impact before / during / after the fix / after clean-up, the diagnosis with evidence, the changes applied in order, the verification verdict, model usage per step, and the full timeline.

## Watching an eval

`make eval` runs 8 GameDays back to back (4 scenarios, with and without runbooks). Keep the console open to watch them: each run appears on the timeline like a normal GameDay, with two differences. The experiment step is titled **Experiment plan (fixed by the eval scenario)**, and each approval card is immediately followed by **Auto-approved (eval run)**. Every guardrail still applies, and **Stop GameDay** stops the whole eval (partial results are not written). Starting a GameDay by hand is refused while an eval runs. Each run also writes its own report. Results are in `evals/RESULTS.md` when the eval finishes.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Live health shows `offline` | the MCP server is down: `make status`, then `make mcp` |
| Start is greyed out | a run is in progress; wait, or press **Stop GameDay** |
| "Settings differ from the defaults" warning | an earlier run left a fix in place; tick **Start from a clean shop** or press **Reset shop** |
| "rate limit: at most 5 injections per 10 minutes" | the guardrail; wait, or press **Reset shop** |
| The first answer takes a minute | Ollama is loading the model into memory; later runs are faster |
| Steps take 30-80 s each | the model is the thinking-only `qwen3:4b`; use `make agent MODEL=qwen3:4b-instruct` |
| An approval card does nothing | approvals expire after 10 minutes and count as declined; start again |
