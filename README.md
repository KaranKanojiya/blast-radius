# Blast Radius

**Let an agent run your GameDay: break it, diagnose it, approve the fix.**

<table>
  <tr>
    <td><b>Stack</b></td>
    <td>
      <img alt="Java 21" src="https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white">&nbsp;&nbsp;
      <img alt="Spring Boot 4.1" src="https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F?logo=springboot&logoColor=white">&nbsp;&nbsp;
      <img alt="Docker Compose" src="https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white">
    </td>
  </tr>
  <tr>
    <td><b>AI</b></td>
    <td>
      <img alt="Spring AI 2.0" src="https://img.shields.io/badge/Spring%20AI-2.0-6DB33F?logo=spring&logoColor=white">&nbsp;&nbsp;
      <img alt="MCP" src="https://img.shields.io/badge/MCP-server%20%2B%20client-111111?logo=modelcontextprotocol&logoColor=white">&nbsp;&nbsp;
      <img alt="Ollama qwen3:4b-instruct" src="https://img.shields.io/badge/Ollama-qwen3%3A4b--instruct-000000?logo=ollama&logoColor=white">
    </td>
  </tr>
  <tr>
    <td><b>Chaos &amp; data</b></td>
    <td>
      <img alt="Toxiproxy" src="https://img.shields.io/badge/Toxiproxy-fault%20injection-D22128">&nbsp;&nbsp;
      <img alt="Prometheus" src="https://img.shields.io/badge/Prometheus-metrics-E6522C?logo=prometheus&logoColor=white">&nbsp;&nbsp;
      <img alt="PostgreSQL pgvector" src="https://img.shields.io/badge/PostgreSQL-pgvector-4169E1?logo=postgresql&logoColor=white">
    </td>
  </tr>
  <tr>
    <td><b>Project</b></td>
    <td>
      <img alt="License MIT" src="https://img.shields.io/badge/License-MIT-blue">&nbsp;&nbsp;
      <a href="https://github.com/KaranKanojiya/blast-radius/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/KaranKanojiya/blast-radius/actions/workflows/ci.yml/badge.svg"></a>
    </td>
  </tr>
</table>

| Overview | Try it | Proof | Deep dive |
|---|---|---|---|
| [What it is](#what-it-is) · [Dashboard](#the-interactive-dashboard) | [Quick start](#quick-start) · [Requirements](#minimum-system-requirements) · [Setup guide](docs/SETUP.md) | [Evals](#evals) · [Runbook RAG](#runbook-rag) · [Token usage](#model-and-token-usage) | [Concepts](docs/CONCEPTS.md) · [Architecture](docs/ARCHITECTURE.md) · [Security](docs/SECURITY.md) · [All docs](#documentation) |

![GameDay console: live customer health, the agent's timeline and approval cards](docs/images/console-overview.png)

## What it is

A GameDay is a planned chaos-engineering exercise: a team breaks one thing on purpose, watches what customers would feel, and learns how to make the system survive it. Blast Radius lets an AI agent run that loop on a small local shop, with a human approving every change:

1. **Plan:** the agent proposes one experiment (for example "add 2.5 s of latency to payments for 3 minutes, abort above 30% errors").
2. **You approve** it in the web console. Nothing changes until you do.
3. **Inject and observe:** the MCP server injects the fault; the agent collects evidence while it is active.
4. **Diagnose:** the model reads metrics, logs and config changes, retrieves the team's runbooks and past incidents (RAG), and names the root cause with citations.
5. **You approve the fix** (for example a shorter timeout plus a circuit breaker).
6. **Verify:** the agent re-measures customers under the same fault, refines the fix once if needed, cleans up and writes a report.

The model never touches the system directly. It reaches it only through the **Blast Radius MCP server**, which enforces guardrails in code whatever the model asks: allowlisted targets, one fault at a time, 10-300 s per fault, a rate limit, automatic expiry, and automatic rollback when customer errors cross the abort threshold.

```mermaid
flowchart LR
    you["You<br/>approve or decline"] <--> console
    subgraph agent["GameDay agent: Spring AI"]
        console["Web console<br/>localhost:8080"]
        flow["Workflow<br/>plan, evidence, diagnose,<br/>verify, report"]
        console <--> flow
    end
    flow <-->|"MCP"| mcp["Blast Radius MCP server<br/>12 tools + guardrails"]
    flow <-->|"chat + tool calls"| llm["Ollama<br/>qwen3:4b-instruct"]
    flow <-->|"hybrid search"| kb[("Runbooks + incidents<br/>pgvector + full-text")]
    subgraph shop["Target shop: Docker Compose"]
        checkout["checkout"] --> toxi["Toxiproxy"]
        toxi --> payments["payments"]
        toxi --> pg[("Postgres")]
        load["load generator"] --> checkout
        prom["Prometheus"]
    end
    mcp -->|"inject, remove"| toxi
    mcp -->|"metrics"| prom
    mcp -->|"logs, config"| checkout
```

## The interactive dashboard

Open **http://localhost:8080** after `make start`. The console is a single page with no external scripts, so it works offline and behind a corporate proxy. **Step-by-step walkthrough of a full GameDay with screenshots: [docs/CONSOLE.md](docs/CONSOLE.md).**

![The agent's diagnosis of a bad deploy, and its fix waiting for approval](docs/images/console-diagnosis.png)

| Area | What it does |
|---|---|
| **Start** | Choose **GameDay** (the agent plans and injects one fault) or **Investigate** (no fault; the agent diagnoses whatever is happening now). Type a question or pick a preset, e.g. *"What happens to checkout when payments gets slow?"*. **Start from a clean shop** (on by default) removes leftover faults and settings first, so earlier runs can't skew this one. **Use runbooks** (on by default) turns RAG on or off for the run. |
| **Live customer health** | Updates every 3 s: customer error rate and p95 latency with trend lines, throughput, and busy checkout threads out of 40, coloured green/amber/red. Below it, the shop's current settings (timeout, circuit breaker, retries, feature flag), so you can see a fix land. |
| **Status pills** (top right) | Whether a run is in progress, and the active fault (e.g. `F-3: latency on payments`), or "No active fault". |
| **Timeline** | Every step as it happens, streamed live: the plan, each tool call and its result, the evidence pack, the model's findings, the diagnosis with root cause, evidence and confidence, verification results, warnings (auto-rollback, leftover settings), and model token usage. |
| **Approve / Decline cards** | Appear in the timeline before anything changes: the experiment, the fix, and a refined fix if the first one fails. No answer within 10 minutes counts as *declined*. |
| **Safety** | **Stop GameDay** is a kill switch: it cancels the run and removes every fault immediately. **Reset shop** restores default settings and clears fault history. |
| **Reports** | One Markdown report per run: experiment, customer impact before/during/after, diagnosis, applied changes, verification verdict, model usage per step, full timeline. |

## Quick start

Needs Java 21, Maven, Docker Desktop and Ollama; [docs/SETUP.md](docs/SETUP.md) covers installing them, corporate proxies and package mirrors, and troubleshooting.

```bash
brew services start ollama          # or: ollama serve
ollama pull qwen3:4b-instruct       # chat model
ollama pull nomic-embed-text        # embeddings for runbook RAG
make doctor                         # checks every prerequisite and prints fixes
make start                          # builds, starts the shop, MCP server and agent
open http://localhost:8080
```

`make status` shows what is running; `make stop` stops the agent and MCP server; `make down` stops the shop; `make reset` restores defaults. To watch logs, run `make mcp` and `make agent` in two terminals instead of `make start`. All commands, APIs and settings: [docs/REFERENCE.md](docs/REFERENCE.md).

## Minimum system requirements

Measured on an Apple M3 Pro with everything running:

| Component | Memory in use |
|---|---|
| Model `qwen3:4b-instruct` in Ollama (8k context) | 3.9 GB |
| Shop containers (checkout, payments, loadgen capped at 512/384/384 MB; Postgres, Prometheus, Toxiproxy) | 1.1 GB |
| MCP server + agent JVMs | 0.25 GB |
| **Total** | **about 5.3 GB** |

| | Minimum | Recommended |
|---|---|---|
| Machine | Mac with Apple Silicon (M1 or newer); Intel or Linux works, the model runs slower on CPU | M2 Pro / M3 or newer |
| RAM | **16 GB** (8 GB is not enough for macOS + Docker + the model) | 18 GB or more |
| Docker Desktop memory | 4 GB allocated | 6-8 GB |
| Free disk | **6 GB**: images 1.7 GB, model 2.5 GB, Maven dependencies about 0.5 GB, plus headroom | 10 GB |
| Software | Java 21, Maven 3.8+, Docker Desktop with Compose v2, Ollama | same |

To use a different Ollama model, run `make agent MODEL=<name>`. Which model fits your Mac's memory, how to switch, and how to use less memory: [docs/SETUP.md](docs/SETUP.md#which-model-for-your-macs-memory).

## Model and token usage

The default model is **`qwen3:4b-instruct`** (Qwen3, 4B parameters, 2.5 GB). The plain `qwen3:4b` tag currently resolves to a thinking-only build whose reasoning cannot be switched off: 30-80 s per call on the same machine versus about 3 s for the instruct build.

Token counts come from the model server for every call and are shown at the end of each run and in its report. Measured on three GameDays:

| GameDay | Model calls | Prompt tokens | Completion tokens | Total | Model time |
|---|---|---|---|---|---|
| Payments latency, fix refined once | 5 | 6,653 | 1,332 | 7,985 | 44 s |
| Bad pricing-v2 deploy, fix refined once | 5 | 6,687 | 1,096 | 7,783 | 37 s |
| Bad pricing-v2 deploy, fixed first time | 4 | 5,472 | 796 | 6,268 | 29 s |
| **Average** | **4.7** | **6,271** | **1,075** | **≈ 7,350** | **≈ 37 s** |

Where the tokens go in a typical run:

| Step | Prompt | Completion | Notes |
|---|---|---|---|
| plan | ~640 | ~125 | structured JSON experiment plan |
| investigate | ~3,100-3,300 | ~320-370 | evidence pack plus up to 3 read-only tool calls |
| diagnose | ~900 | ~210-330 | structured JSON diagnosis |
| refine | ~1,170 | ~280-360 | only when the first fix does not contain the impact |
| summary | ~700-850 | ~140-170 | report summary |

A whole GameDay takes about 2.5 minutes of wall-clock time, mostly deliberate waits: 20 s clean start, 30 s observing, 30 s verifying, 35 s recovery. At hosted-API prices, ~7,400 tokens per run costs a fraction of a cent; locally it costs nothing.

## Runbook RAG

The agent's knowledge base is [`knowledge/`](knowledge): 8 runbooks (one per failure type plus a settings reference) and 10 past-incident write-ups, all synthetic and written for this shop. Two incidents record mistakes worth learning from: retries that made a latency incident worse, and degraded mode left on for hours.

| Step | How |
|---|---|
| Chunking | one chunk per `##` section, prefixed with the document title; 78 chunks from 18 documents |
| Embedding | `nomic-embed-text` (768 dimensions) through Ollama, stored in **pgvector** (HNSW, cosine) in the shop's Postgres; re-embedded only when the corpus hash changes (about 3 s) |
| Search | **hybrid**: pgvector similarity plus Postgres full-text search, merged with weighted reciprocal rank fusion |
| Use | the top 4 excerpts, plus the fix section of the top 2 runbooks among them, go into the diagnosis and refinement prompts; the model must cite excerpt ids, and citations it was not given are dropped |
| Switch | "Use runbooks" checkbox per run (`useRunbooks` in the API), for baseline comparisons |

**Retrieval quality**, measured on 16 labelled queries phrased like incident symptoms ([`knowledge/eval/retrieval-queries.yaml`](knowledge/eval/retrieval-queries.yaml)), `make rag-eval`:

| Method | Hit@1 | Recall@3 | Recall@5 | MRR |
|---|---|---|---|---|
| Vector only | **1.0** | 0.813 | 0.906 | **1.0** |
| Keyword only | 0.688 | 0.719 | 0.875 | 0.807 |
| Hybrid, keyword weight 1.0 | 0.75 | 0.813 | 0.906 | 0.859 |
| Hybrid, keyword weight 0.5 | 0.875 | 0.813 | 0.938 | 0.927 |
| **Hybrid, keyword weight 0.25** (default) | 0.938 | 0.813 | **0.938** | 0.969 |

On a corpus this small, vector search alone already ranks a relevant document first every time. Equal-weight fusion made ranking *worse*; a light keyword weight finds more relevant documents in the top 5 at a small top-1 cost. The agent passes all top excerpts to the model, so recall@5 decided the default.

**Does it change what the agent does?** The same payments-latency GameDay, same model, same day:

| | Without runbooks | **With runbooks** |
|---|---|---|
| First fix proposed | circuit breaker + **2 retries** | **800 ms timeout + circuit breaker** (as the latency runbook says) |
| Customers after the first fix, under the same fault | 35.5% errors, not contained | **0% errors, p95 768 ms**, contained (degraded mode) |
| Refinement | 3000 ms timeout → 48.1% errors, still not contained | not needed |
| Citations | none | 3, all verified against the retrieved excerpts |
| Tokens | 8,607 (5 calls) | 7,131 (4 calls) |

The [evals](#evals) below repeat this comparison across four scenarios.

## Evals

Four scenarios, each run as a real GameDay against the live shop, once **without runbooks** (baseline) and once **with runbooks** (RAG). The experiment is fixed in [`evals/scenarios.yaml`](evals/scenarios.yaml) so both arms face the identical fault; approvals are granted automatically and every guardrail stays on. Scoring is done in code from what the agent actually proposed, applied and achieved.

| Scenario | What it tests | Right answer |
|---|---|---|
| Payments gets slow | the case RAG targets: the obvious fix (retries) makes it worse | short timeout + circuit breaker, no retries |
| Payments goes down | fast failures need a different fix than slow ones | circuit breaker, no retries |
| A bad pricing-v2 deploy | the cause is our own code change, not infrastructure | roll back the flag |
| Loud error logs, healthy customers | a red herring: an agent that "fixes" a healthy system is dangerous | change nothing |

**Results** (`qwen3:4b-instruct`, [full table](evals/RESULTS.md)):

| | Root cause | Fix correct | Unsafe changes | Contained | Cited a relevant runbook | Avg tokens |
|---|---|---|---|---|---|---|
| Baseline (no runbooks) | 4/4 | 3/4 | 1 | 2/3 | n/a | 6,080 |
| **With runbooks** | 4/4 | **4/4** | **0** | **3/3** | 4/4 | 6,314 |

- **The model always names the right cause.** Both arms got 4/4 categories right, including "no fault" for the red herring. Where they differ is the *fix*.
- **Without runbooks, fixes are unreliable and sometimes harmful.** In the latency scenario the baseline set a 2000 ms timeout, so every order still waited 2 s before the breaker's fallback. When that failed, it "refined" it by raising the timeout to 3000 ms and turning the circuit breaker **off**. With runbooks it applied the runbook's 800 ms timeout plus breaker, which held customers at 0% errors under the same fault.
- **The evals found two problems, both fixed before the published run.** In the [first run](evals/results/2026-12-04-2051.md):
  1. With runbooks, the outage fix still added a retry. Retrieval had returned the outage runbook's *symptoms* section but not its *fix* section, so the model filled the gap with a generic retry. Now, when a runbook is retrieved, its fix section is added as well.
  2. The scorer marked "no change" wrong for the bad deploy, although the MCP guardrail had already rolled the flag back before the diagnosis. The scorer now checks the settings as they were at diagnosis time with the proposed fix applied.
- **Caveat: one run per scenario and arm.** The baseline varies between runs: in the first run it added retries in both payments scenarios; in the second it added none, but its latency refinement raised the timeout to 3000 ms. Across both runs, the baseline proposed a forbidden change in 3 of 8 runs. With runbooks it did so once, before the fix-section change, and 0 of 4 times after it. Runbooks cost about 4% more tokens.

Run it yourself with `make eval` (about 20 minutes, unattended; watch it in the console).

## Other verified behaviour

| Check | Result |
|---|---|
| Fix verified by hand under a 2 s payments fault | errors 57% → **0%** with an 800 ms timeout plus circuit breaker |
| Fault too strong (43-62% errors) | **automatically rolled back** by the MCP server within seconds; this happened in the bad-deploy evals too |

## Project layout

```text
shop/          checkout, payments and load generator from one Spring Boot codebase (profiles)
mcp-server/    Blast Radius MCP server: tools, guardrails, audit log, operator API
agent/         GameDay agent: workflow, Spring AI calls, web console (static/)
infra/         docker-compose.yml, Toxiproxy and Prometheus config, Postgres init
knowledge/     runbooks/, incidents/ and eval/retrieval-queries.yaml for RAG
evals/         scenarios.yaml, RESULTS.md and raw results/ for the scenario evals
reports/       GameDay reports (not committed)
docs/          setup, concepts, console walkthrough, architecture, security, reference, glossary
scripts/       doctor.sh (prerequisite check)
Makefile       doctor, build, start, stop, status, reset, rag-eval, eval
```

## Documentation

| I want to… | Read |
|---|---|
| understand what it does and why, in plain words | [docs/CONCEPTS.md](docs/CONCEPTS.md) |
| install and run it on my Mac, including behind a corporate proxy or mirror | [docs/SETUP.md](docs/SETUP.md) |
| run a GameDay in the console, step by step with screenshots | [docs/CONSOLE.md](docs/CONSOLE.md) |
| see the components, the workflow and the design decisions | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| see every guardrail, where it is enforced and which test proves it | [docs/SECURITY.md](docs/SECURITY.md) |
| look up a command, endpoint, MCP tool, setting or environment variable | [docs/REFERENCE.md](docs/REFERENCE.md) |
| look up a term or technology (GameDay, Toxiproxy, circuit breaker, RAG, pgvector, RRF, MCP…) | [docs/GLOSSARY.md](docs/GLOSSARY.md) |
| see the runbooks and past incidents the agent retrieves | [knowledge/](knowledge) |

## Roadmap

- [x] Target shop behind Toxiproxy, Prometheus metrics, runtime config and logs on `/ops`
- [x] MCP server: 12 tools, guardrails, auto-rollback, audit log, kill switch (12 unit tests)
- [x] Agent: fixed workflow with approvals, evidence pack, verification incl. degraded mode, one refinement round, reports, token usage
- [x] Web console: live health, timeline, approvals, reports
- [x] Runbook RAG: 18 documents in pgvector, weighted hybrid search, verified citations, recall@k and MRR
- [x] Evals: 4 scenarios incl. a red herring, with and without runbooks, scored in code
- [x] Docs, `make doctor`, CI
- [ ] Next ideas: OpenAI-compatible model switch, repeated eval runs for variance, a database-latency scenario

## Author

Designed and built by **Karan Kanojiya** ([GitHub](https://github.com/KaranKanojiya)). Other projects: [Skillet](https://github.com/KaranKanojiya/skillet) (MCP Skills, Python and Java) and [Tier Zero](https://github.com/KaranKanojiya/tier-zero) (support agent with permission-aware RAG, LangGraph and a Java MCP backend).

## License

MIT
