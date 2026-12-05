# AGENTS.md: Blast Radius

Context for AI coding agents (Cursor, Claude Code, Codex and others) working in this repo. Humans start at [README.md](README.md).

## What this project is

Blast Radius lets an AI agent run a **GameDay** (a planned chaos-engineering exercise) on a small local shop, with a human approving every change. The agent plans one fault, injects it through an MCP server, watches customer impact, diagnoses the root cause with the team's runbooks (RAG), proposes a fix, verifies it under the same fault, and writes a report. Everything is Java 21 + Spring Boot 4.1 + Spring AI 2.0, runs locally with Ollama, and **all data is synthetic**.

| Module | Port | Role |
|---|---|---|
| `shop/` | checkout 8081, loadgen 8082, payments 8083 (Docker) | the target system: one Spring Boot codebase run as three services by profile; runtime config and in-memory logs on `/ops` |
| `mcp-server/` | 8090 | the **Blast Radius MCP server**: 12 tools plus guardrails enforced in code, audit log, operator API (`/api/stop` kill switch, `/api/reset`, `/api/faults`, `/api/audit`) |
| `agent/` | 8080 | the GameDay agent: fixed workflow, Spring AI calls to Ollama, MCP client, runbook RAG, evals, and the web console (`static/`) |

Infrastructure (`infra/docker-compose.yml`): Postgres with pgvector (5433 on the host, used for the knowledge base; the shop reaches it through Toxiproxy), Toxiproxy (8474, API used only by the MCP server), Prometheus (9090). Ollama on 11434: `qwen3:4b-instruct` for chat, `nomic-embed-text` for embeddings.

## How a GameDay works

The workflow is fixed in code (`agent/.../gameday/GameDayService.java`); the model fills in each step, it does not decide the order.

1. **Start:** the user picks **GameDay** (inject a fault) or **Investigate** (diagnose what is happening now) in the console at http://localhost:8080. "Start from a clean shop" removes leftover faults and settings; "Use runbooks" toggles RAG.
2. **Plan:** the model proposes one experiment as structured JSON (target, fault type, duration, abort threshold).
3. **Approval:** an Approve / Decline card appears in the timeline (`ApprovalGate`). Nothing changes until the user approves; no answer in 10 minutes counts as declined.
4. **Inject and observe:** the agent calls the MCP server, which applies the fault through Toxiproxy (latency, outage, connection resets on `payments` or `postgres`) or a feature flag (`pricing-v2` bad deploy). `EvidenceCollector` gathers metrics, logs and config changes while it is active.
5. **Diagnose:** the model reads the evidence pack, may call up to 3 read-only tools, and gets the top runbook and incident excerpts from hybrid search (pgvector + Postgres full-text, weighted reciprocal rank fusion). It must cite excerpt ids; citations it wasn't given are dropped.
6. **Fix approval and verify:** the proposed fix (timeouts, circuit breaker, retries, flag rollback, or "change nothing") needs approval, is applied through the MCP server, then customers are re-measured under the same fault. One refinement round if the impact isn't contained.
7. **Clean up and report:** faults are removed, a Markdown report goes to `reports/` with impact before/during/after, diagnosis, changes, verdict and token usage per step.

**MCP server guardrails (enforced whatever the model asks, in `mcp-server/.../guard/FaultService.java`):** allowlisted targets and flags, one fault at a time, 10-300 s per fault, a rate limit, automatic expiry, and **automatic rollback** when customer errors cross the abort threshold. Every change is audited.

## Repository map

```text
shop/src/main/java/dev/blastradius/shop/
  checkout/            CheckoutController, PaymentsClient, CircuitBreaker, InventorySync
  payments/            PaymentsController
  loadgen/             LoadGenerator (25 rps)
  ops/                 OpsConfig (runtime settings), OpsController, OpsLog
mcp-server/src/main/java/dev/blastradius/mcp/
  tools/GameDayTools   the 12 MCP tools (read-only health, metrics, logs, config; fault injection; settings changes)
  guard/               FaultService (guardrails, expiry, auto-rollback), AuditLog, GuardrailViolation
  target/              ToxiproxyClient, ShopOpsClient, Telemetry (Prometheus)
  api/ControlApi       operator endpoints: live health, faults, audit, stop (kill switch), reset
agent/src/main/java/dev/blastradius/agent/
  gameday/             GameDayService (workflow), Prompts, EvidenceCollector, Scoring, EvalService, ReportWriter, ModelUsage
  knowledge/           KnowledgeBase (pgvector + full-text, RRF), MarkdownChunker, RetrievalEval
  timeline/            Timeline (live events over SSE), ApprovalGate
  tools/               McpTools (MCP client), ControlClient
  web/                 GameDayController, KnowledgeController, EvalController
  resources/static/    the console (vanilla HTML/CSS/JS, no external scripts)
knowledge/             runbooks/, incidents/ (synthetic) and eval/retrieval-queries.yaml
evals/                 scenarios.yaml (4 scenarios), RESULTS.md, results/
infra/                 docker-compose.yml, Toxiproxy and Prometheus config, Postgres init
docs/                  SETUP, CONCEPTS, CONSOLE, ARCHITECTURE, SECURITY, REFERENCE, GLOSSARY
scripts/doctor.sh      prerequisite checker
```

## Commands

Everything goes through the Makefile (`make help` lists targets).

```bash
make doctor          # Java, Maven, Docker, Ollama, models, ports, with fixes
make build           # build all modules (runs unit tests)
make test            # unit tests only
make start           # shop in Docker, then MCP server and agent in the background (logs in .run/)
make status          # what is running
make stop            # stop agent + MCP server (shop keeps running); make down stops the shop
make reset           # remove all faults and restore shop defaults
make mcp / make agent    # run either in the foreground instead of make start
make agent MODEL=<name>  # use another Ollama model (BR_MODEL)
make rag-eval        # retrieval metrics for vector, keyword and hybrid search (agent must be running)
make eval            # 4 scenarios × with/without runbooks, live, about 20 minutes; writes evals/RESULTS.md
make logs            # follow agent and MCP server logs
```

CI (`.github/workflows/ci.yml`): `mvn -B package` (shop, MCP guardrails, agent workflow, RAG, eval scoring tests) and a check that every eval scenario parses and its conditions are valid.

## Rules for changes

- **The model never touches the system directly.** Every change goes through an MCP tool, and every limit is enforced in `FaultService`, not in prompts. Don't add tools that bypass the guardrails, and keep new write tools behind approval.
- **Humans approve every change:** experiments, fixes and refined fixes all go through `ApprovalGate`.
- **The workflow order lives in code.** Change steps in `GameDayService`, prompts in `Prompts`; keep structured JSON outputs validated.
- **Evals are scored in code** (`Scoring`) from what the agent actually proposed, applied and achieved. After changing prompts, retrieval or the workflow, re-run `make eval` and update `evals/RESULTS.md`.
- **New runbooks or incidents** go into `knowledge/` (one chunk per `##` section); the knowledge base re-embeds when the corpus hash changes. Add a labelled query to `knowledge/eval/retrieval-queries.yaml` if retrieval should find it.
- **Synthetic data only.** No real company names, hosts, incidents or credentials.
- **No secrets in code.** Settings come from environment variables (`BR_*`, see `docs/REFERENCE.md`).
- Keep docs in step: commands, endpoints and tools in `docs/REFERENCE.md`, guardrails in `docs/SECURITY.md`, console flows in `docs/CONSOLE.md`.
- Mermaid in docs: short ids with quoted labels, no reserved words as node ids, no `;` in sequence-diagram messages.

## Gotchas

- `make start` needs Docker Desktop running and Ollama serving with both models pulled; `make doctor` checks all of it.
- A fault that is too strong is rolled back by the MCP server within seconds; that's the guardrail working, not a bug.
- The plain `qwen3:4b` Ollama tag is a thinking-only build (30-80 s per call); the default is `qwen3:4b-instruct`.
- Only one GameDay or eval runs at a time; `make eval` refuses to start if the agent is busy.
- Reports in `reports/` are not committed.

## Read more

| Topic | File |
|---|---|
| What it does and why, in plain words | [docs/CONCEPTS.md](docs/CONCEPTS.md) |
| Install, corporate proxy and mirrors, model choice per Mac memory | [docs/SETUP.md](docs/SETUP.md) |
| A full GameDay in the console with screenshots | [docs/CONSOLE.md](docs/CONSOLE.md) |
| Components, workflow, design decisions | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| Every guardrail, where it is enforced, which test proves it | [docs/SECURITY.md](docs/SECURITY.md) |
| Commands, endpoints, MCP tools, settings | [docs/REFERENCE.md](docs/REFERENCE.md) |
| Terms | [docs/GLOSSARY.md](docs/GLOSSARY.md) |
