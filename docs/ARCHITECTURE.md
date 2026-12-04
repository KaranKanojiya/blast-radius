# Architecture

[Docs index](README.md) · [Project README](../README.md) · [Concepts](CONCEPTS.md)

**On this page:** [Components](#components) · [Modules and key classes](#modules-and-key-classes) · [The GameDay workflow](#the-gameday-workflow) · [Runbook RAG](#runbook-rag) · [Live timeline and approvals](#live-timeline-and-approvals) · [Evals](#evals) · [Design decisions](#design-decisions)

## Components

```mermaid
flowchart TB
    browser["Browser<br/>console on :8080"]
    subgraph agentBox["agent :8080"]
        web["web<br/>REST + SSE"]
        flow["gameday<br/>GameDayService"]
        evals["EvalService"]
        kb["knowledge<br/>KnowledgeBase"]
        tl["timeline<br/>Timeline + ApprovalGate"]
    end
    subgraph mcpBox["mcp-server :8090"]
        tools["GameDayTools<br/>12 MCP tools"]
        guard["FaultService<br/>guardrails + watchdog"]
        ctl["ControlApi<br/>operator REST"]
        audit["AuditLog"]
    end
    subgraph shop["Docker Compose"]
        checkout["checkout :8081"]
        payments["payments :8083"]
        loadgen["loadgen :8082"]
        toxi["Toxiproxy :8474"]
        pg[("Postgres :5433<br/>shop + knowledge")]
        prom["Prometheus :9090"]
    end
    ollama["Ollama :11434<br/>chat + embeddings"]

    browser <--> web
    web --> flow
    web --> evals
    evals --> flow
    flow <--> tl
    tl --> web
    flow -->|"MCP streamable HTTP"| tools
    flow -->|"REST: live, stop, reset"| ctl
    flow --> kb
    flow --> ollama
    kb --> ollama
    kb --> pg
    tools --> guard
    tools --> audit
    guard --> toxi
    guard -->|"/ops/config"| checkout
    tools -->|"PromQL"| prom
    tools -->|"/ops/logs, /ops/changes"| checkout
    loadgen --> checkout
    checkout --> toxi
    toxi --> payments
    toxi --> pg
    prom -->|"scrape"| checkout
```

Three processes you start, plus the shop in Docker and Ollama. The agent never talks to the shop or Toxiproxy directly: **every read and every change goes through the MCP server**, which is where the guardrails live. The only non-MCP calls are the operator endpoints (`/api/live`, `/api/stop`, `/api/reset`, `/api/noise`) that the console and the eval harness use, which are the same switches a human operator would have.

## Modules and key classes

One Maven multi-module build (Java 21, Spring Boot 4.1, Spring AI 2.0).

| Module | Class | Responsibility |
|---|---|---|
| `shop` | `CheckoutController`, `PaymentsClient`, `CircuitBreaker` | the order flow: price, charge payments with timeout, retries and an optional breaker with an "order pending" fallback |
| | `OpsConfig`, `OpsController`, `OpsLog` | runtime settings, change log and in-memory logs on `/ops`, so faults and fixes apply without restarts |
| | `InventorySync` | a background job whose loud, harmless errors can be switched on (the red-herring scenario) |
| | `LoadGenerator` | steady customer traffic (the `loadgen` profile) |
| `mcp-server` | `GameDayTools` | the 12 `@Tool` methods; every call is written to the audit log as `ok`, `refused` or `error` |
| | `FaultService` | fault lifecycle and guardrails; a scheduled watchdog expires faults and rolls back on two consecutive abort-threshold breaches |
| | `ToxiproxyClient`, `Telemetry`, `ShopOpsClient` | thin clients for Toxiproxy, Prometheus (PromQL) and the shop's `/ops` |
| | `ControlApi` | operator REST: live health, faults, audit, kill switch, reset, noise |
| `agent` | `GameDayService` | the workflow, prompts, validation of model output, verification, refinement |
| | `EvidenceCollector` | the evidence pack: steady state, metric windows, grouped logs, recent changes, config |
| | `McpTools` | the MCP client view: read-only tools for the model, all tools for the workflow |
| | `KnowledgeBase`, `MarkdownChunker`, `RetrievalEval` | ingest, embed, hybrid search, retrieval metrics |
| | `Timeline`, `ApprovalGate` | live event stream and human-in-the-loop approvals |
| | `ReportWriter`, `ModelUsage` | Markdown reports and per-step token accounting |
| | `EvalService`, `Scoring` | scenario evals and their scoring rules |

## The GameDay workflow

```mermaid
stateDiagram-v2
    [*] --> CleanStart: optional
    CleanStart --> Plan
    [*] --> Plan
    Plan --> ApproveExperiment
    ApproveExperiment --> Declined: no / timeout
    ApproveExperiment --> InjectObserve: yes
    InjectObserve --> Evidence
    Evidence --> Investigate
    Investigate --> Retrieve
    Retrieve --> Diagnose
    Diagnose --> Report: no fix proposed
    Diagnose --> ApproveFix
    ApproveFix --> Report: no
    ApproveFix --> ApplyVerify: yes
    ApplyVerify --> Report: contained
    ApplyVerify --> Refine: not contained, first time
    Refine --> ApproveFix: different change
    Refine --> Report: same change again
    Declined --> [*]
    Report --> [*]
```

| Step | Model call | Output | Validation in code |
|---|---|---|---|
| Plan | 1, structured | `ExperimentPlan` | fault type and target allowlisted; latency 50-5000 ms; duration clamped to 120-240 s; abort threshold 10-50% |
| Observe | none | metrics during a 30 s window | n/a |
| Evidence pack | none | collected right after observing, while the fault is still active | n/a |
| Investigate | 1, with up to 3 read-only tool calls | findings text | tool budget enforced; only read-only tools offered |
| Diagnose | 1, structured | `Diagnosis(customerImpact, rootCause, category, evidence, fix, confidence, citations)` | category from a fixed list; fix keys restricted to 4 settings; citations kept only if they match a retrieved excerpt; `no_fault` forces an empty fix |
| Apply and verify | none | customers re-measured for 30 s under the same fault | contained = errors below 5% and p95 below 1 s; a fix that only worked through the breaker's fallback is reported as degraded mode |
| Refine | 1, structured, at most once | new `Diagnosis` | identical change set is detected and the run stops |
| Summary | 1 | text | `<think>` blocks stripped |

For a bad deploy the fix *is* the rollback, so verification does not re-inject the fault (that would turn the flag back on).

## Runbook RAG

| Stage | Implementation |
|---|---|
| Corpus | `knowledge/runbooks/*.md`, `knowledge/incidents/*.md` (synthetic, written for this shop) |
| Chunking | `MarkdownChunker`: one chunk per `##` section, prefixed with the document title; id `path#section-slug` |
| Embedding | `nomic-embed-text` via Spring AI's Ollama embedding model, 768 dimensions |
| Store | Spring AI `PgVectorStore`, table `kb_chunks`, HNSW index, cosine distance |
| Change detection | SHA-256 of the corpus; re-embedded only when it changes |
| Keyword search | Postgres full-text over the same chunks (GIN index on `to_tsvector`, ranked by `ts_rank_cd`); the query is an OR of the meaningful words, restricted to `[a-z0-9]` so text can never form tsquery syntax |
| Fusion | weighted reciprocal rank fusion, keyword weight 0.25 (picked by `make rag-eval`) |
| Query | the model's findings plus the log section of the evidence pack |
| Fix-section expansion | `withFixSections`: for the top 2 runbooks among the hits, add the runbook's `#fix` chunk if it wasn't retrieved. Symptom sections match the evidence best, but the remedy lives in its own section; the first eval run showed the model inventing a retry when it was missing |
| Use | the excerpts go into the diagnose and refine prompts; the model must cite excerpt ids |

## Live timeline and approvals

The timeline is a list of events (step, tool call, result, approval, decision, warning, usage) kept for the current run. The browser subscribes with **Server-Sent Events** on `/api/events`; each subscriber gets its own queue drained on a virtual thread, so a slow or sleeping tab cannot block the workflow. A reconnecting browser receives the run's full history again, so nothing is lost when a tab sleeps.

`ApprovalGate.request()` emits an approval event and blocks the workflow thread on a future until `POST /api/approvals/{id}` answers it or 10 minutes pass (timeout = declined). During eval runs, auto-approve is switched on: each approval is still emitted, followed by an "Auto-approved (eval run)" decision, so the timeline shows exactly what would have been asked.

## Evals

`EvalService` reads [`evals/scenarios.yaml`](../evals/scenarios.yaml) (SnakeYAML `SafeConstructor`), and runs each scenario twice, without and with runbooks, as real GameDays against the live shop:

- GameDay scenarios use a **fixed experiment plan** from the YAML instead of the model's plan, so both arms face the identical fault, and start from a clean shop.
- The red-herring scenario switches on the noisy inventory job, waits 30 s for its errors to fill the log window, then runs Investigate mode.

`Scoring` turns what actually happened (diagnosis category, every proposed fix, every applied change, the verification verdict, citations) into root cause / fix correct / unsafe / contained / cited. Required conditions are checked against the settings at diagnosis time with the first fix on top, because a guardrail may already have rolled the fault back (the bad-deploy fault often crosses the 50% abort threshold). Results go to `evals/RESULTS.md` and `evals/results/<timestamp>.json`.

## Design decisions

| Decision | Why | Trade-off |
|---|---|---|
| MCP server as the only door to the system | guardrails live in one place, in code, testable without a model; any MCP-capable agent could drive it | an extra process and hop |
| Fixed workflow, model reasons inside steps | a 4B model follows a 9-step procedure unreliably, but reads evidence well | less "agentic"; adding a step means changing code |
| Evidence pack collected by code | an early version let the model fetch evidence; by the time it called tools, the fault had expired | the model sees what code chose to collect (plus 3 tool calls of its own) |
| Structured output into Java records | parse, validate and clamp instead of trusting free text | the model occasionally produces JSON that fails parsing; the run stops cleanly |
| Verify under the same fault | "the error rate went down" after removing the fault proves nothing | adds 30-60 s per run |
| Hybrid retrieval with a light keyword weight | measured: best recall@5; equal-weight fusion made ranking worse | on a corpus this small, vector-only is nearly as good |
| `qwen3:4b-instruct`, 8k context | 3 s per call vs 30-80 s for the thinking build; 8k instead of the 32k default saves 3.7 GB of RAM | weaker fixes without runbooks; prompts must stay under ~6k tokens |
| Per-subscriber SSE queues | one stalled browser tab once held an approval for 7 minutes | a little more memory per open tab |
| Knowledge in the shop's Postgres | one database, nothing extra to install | the agent depends on the shop's container being up |
