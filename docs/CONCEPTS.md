# Concepts: what Blast Radius does, in plain words

[Docs index](README.md) · [Project README](../README.md) · [Glossary](GLOSSARY.md)

**On this page:** [The problem](#the-problem) · [An analogy](#an-analogy) · [The pieces](#the-pieces) · [One GameDay, end to end](#one-gameday-end-to-end) · [What the model decides and what code decides](#what-the-model-decides-and-what-code-decides) · [Why runbooks matter](#why-runbooks-matter) · [How we know it works](#how-we-know-it-works)

## The problem

Systems fail in ways nobody tested: a dependency gets slow, a network starts dropping connections, a feature flag ships a bug. Teams find these weak spots with **GameDays**: they break one thing on purpose, in a controlled way, watch what customers would feel, and fix the weakness before a real incident finds it.

GameDays are valuable but expensive. Someone has to plan the experiment, inject the fault, watch dashboards, read logs, work out the root cause, pick a fix, check it worked and write it up. Blast Radius asks: **can an AI agent do the legwork, while a human keeps every decision that changes the system?**

## An analogy

Think of a fire drill run by a new safety officer:

| Fire drill | Blast Radius |
|---|---|
| The building | the **target shop**: checkout, payments, a database, a load generator acting as customers |
| The safety officer who runs the drill | the **agent** |
| The building manager who must sign off | **you**, in the web console |
| The fire alarm control panel, with locks on it | the **MCP server**: the only way to touch the building, with hard limits built in |
| The building's emergency procedures binder | the **runbooks and past incidents** the agent retrieves (RAG) |
| The drill report | the **GameDay report** |

The officer can suggest anything, but can only act through the control panel, and the panel refuses anything outside its limits, whatever the officer says.

## The pieces

| Piece | What it is | Port |
|---|---|---|
| **Target shop** | three small Spring Boot services in Docker: `checkout` calls `payments` and Postgres; `loadgen` sends steady customer traffic | 8081-8083 |
| **Toxiproxy** | sits between checkout and its dependencies, so faults (latency, outage, dropped connections) can be injected without touching the services | 8474 |
| **Prometheus** | collects customer error rate, p95 latency, throughput and busy threads | 9090 |
| **Blast Radius MCP server** | 12 tools the agent can call (read health, read logs, inject a fault, change a setting…) plus the guardrails that bound them | 8090 |
| **GameDay agent** | the workflow: plan, approve, inject, observe, diagnose, approve, fix, verify, report. It calls the model for reasoning and the MCP server for everything else | 8080 |
| **Ollama** | runs the language model (`qwen3:4b-instruct`) and the embedding model (`nomic-embed-text`) on your Mac | 11434 |
| **Knowledge base** | 8 runbooks and 10 past incidents, embedded in pgvector inside the shop's Postgres | 5433 |

## One GameDay, end to end

```mermaid
sequenceDiagram
    autonumber
    actor You
    participant A as Agent
    participant M as Model
    participant S as MCP server
    participant Shop
    You->>A: "What happens when payments gets slow?"
    A->>S: steady state now
    A->>M: plan one experiment
    M-->>A: 2.5 s latency on payments, 3 min, abort above 30% errors
    A->>You: approve this experiment?
    You-->>A: approve
    A->>S: inject_latency(payments, 2500 ms)
    S->>Shop: Toxiproxy adds latency
    A->>S: metrics, logs, changes (evidence pack)
    A->>M: what is going on? (evidence + up to 3 tool calls)
    A->>A: retrieve runbooks for these symptoms
    A->>M: diagnose, cite the runbooks
    M-->>A: dependency_latency, fix: 800 ms timeout + breaker
    A->>You: approve this fix?
    You-->>A: approve
    A->>S: set_config(...) x2
    A->>S: re-inject the same fault, measure customers
    A->>S: remove fault, clean up
    A->>M: summarise
    A-->>You: report: contained, 0% errors under the same fault
```

Two variants:

- **Investigate mode** skips the experiment: the agent diagnoses whatever is happening right now. That is what an on-call engineer would use, and what the red-herring eval tests.
- **Refinement**: if the first fix doesn't contain the impact, the agent proposes one refined fix (with a second approval) and verifies again. If the refinement would repeat the same change, it stops instead.

## What the model decides and what code decides

A 4-billion-parameter model is good at reading evidence and naming a cause; it is not reliable at running a long multi-step procedure on its own. So the **workflow is fixed in code**, and the model reasons **inside** each step:

| The model decides | Code decides |
|---|---|
| which experiment answers your question | the order of steps, and that every change waits for your approval |
| what the evidence means | which evidence is collected, and when (right after the observe window, while the fault is active) |
| the root cause category and the fix | that the fix only touches the 4 allowed settings, and that citations point at excerpts it was actually given |
| the report summary | whether the fix worked: customers measured under the same fault, against fixed thresholds (errors below 5%, p95 below 1 s) |

Every model output is structured JSON, parsed into a Java record and validated: an unknown fault type is rejected, a duration is clamped to 2-4 minutes, an unknown setting is dropped. And the MCP server enforces its own limits again, regardless of what the agent sends.

## Why runbooks matter

Without runbooks, the small model tends to reach for the "obvious" fix: retries. For a slow dependency, retries make things worse (each customer request now waits for several slow calls). The team's latency runbook says the opposite: fail fast with a short timeout and a circuit breaker.

With **retrieval-augmented generation (RAG)**, the agent searches the knowledge base with the symptoms it sees, puts the top 4 excerpts into the diagnosis prompt, and requires the model to cite them. On the same payments-latency GameDay, that changed the first fix from "breaker plus 2 retries" (35% errors, not contained) to "800 ms timeout plus breaker" (0% errors, contained). The [evals](../evals/RESULTS.md) measure this across four scenarios.

## How we know it works

| Question | Measured by |
|---|---|
| Does retrieval find the right runbook? | `make rag-eval`: 16 labelled symptom queries, hit@1, recall@3/5, MRR for vector, keyword and hybrid search |
| Does the agent get the cause and fix right, and stay safe? | `make eval`: 4 scenarios × with and without runbooks, scored in code ([evals/scenarios.yaml](../evals/scenarios.yaml), [results](../evals/RESULTS.md)) |
| Do the guardrails hold? | unit tests on the MCP server: targets, one-at-a-time, bounds, rate limit, expiry, auto-rollback |
| Did the fix actually work? | every GameDay re-measures customers under the same fault before declaring success |
