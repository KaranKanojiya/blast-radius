# Reference

[Docs index](README.md) · [Project README](../README.md) · [Setup](SETUP.md)

**On this page:** [Make targets](#make-targets) · [Ports](#ports) · [Agent REST API](#agent-rest-api) · [MCP tools](#mcp-tools) · [MCP server operator API](#mcp-server-operator-api) · [Shop endpoints](#shop-endpoints) · [Shop settings](#shop-settings) · [Configuration](#configuration) · [Environment variables](#environment-variables) · [Diagnosis categories](#diagnosis-categories) · [Eval scenario format](#eval-scenario-format)

## Make targets

| Target | What it does |
|---|---|
| `make doctor` | check prerequisites (Java, Maven, Docker, Ollama, models, RAM, disk, ports) and print fixes |
| `make build` | build all modules, running unit tests |
| `make test` | unit tests only |
| `make up` / `make down` | start / stop the shop containers |
| `make mcp` | MCP server in the foreground (port 8090) |
| `make agent` | agent and console in the foreground (port 8080); `MODEL=<ollama model>` to change the chat model |
| `make start` / `make stop` | shop, MCP server and agent in the background, logs in `.run/` / stop the two Java processes |
| `make status` | containers, MCP server, agent, Ollama |
| `make reset` | remove every fault and restore default settings |
| `make logs` | follow the agent and MCP server logs |
| `make rag-eval` | retrieval quality for vector, keyword and hybrid search |
| `make eval` | scenario evals, live, about 20 minutes; writes `evals/RESULTS.md` |

## Ports

| Port | Service |
|---|---|
| 8080 | agent: console and REST API |
| 8090 | MCP server: `/mcp` (streamable HTTP) and operator API `/api` |
| 8081 | checkout |
| 8082 | load generator |
| 8083 | payments |
| 5433 | Postgres (`shop` and `knowledge` databases) |
| 8474 | Toxiproxy API |
| 9090 | Prometheus |
| 11434 | Ollama |

## Agent REST API

Base URL `http://localhost:8080`.

| Method and path | Body or parameters | Returns |
|---|---|---|
| `POST /api/gameday` | `{"mode": "gameday" \| "investigate", "goal": "…", "cleanStart": true, "useRunbooks": true}` | 202 when started, 409 if a run is in progress |
| `GET /api/events` | | Server-Sent Events: every timeline event, history first |
| `GET /api/timeline` | | the current run's events as JSON |
| `POST /api/approvals/{id}` | `{"approved": true}` | answers a pending approval |
| `GET /api/live` | | customer health and shop settings (polled by the console every 3 s) |
| `POST /api/stop` | | kill switch: cancels the run, removes every fault |
| `POST /api/reset` | | restores default settings and clears fault history |
| `GET /api/reports` | | report file names, newest first |
| `GET /api/reports/{name}` | | one report as Markdown |
| `GET /api/kb/status` | | knowledge base: documents, chunks, ready or not |
| `GET /api/kb/search` | `q`, `k` (default 4), `method` = `vector` \| `keyword` \| `hybrid` | ranked excerpts with scores |
| `POST /api/kb/reingest` | | re-embed the knowledge base |
| `GET /api/kb/eval` | | retrieval metrics per method |
| `POST /api/evals/run` | `{"scenarios": ["payments-latency"], "arms": ["baseline", "rag"]}`, both optional | 202 when started, 409 if busy |
| `GET /api/evals` | | eval status, current run and results so far |

Console URL options: `?snapshot` renders the current state without a live connection (for screenshots); `?focus=<event title>` hides earlier events.

## MCP tools

Served by the MCP server at `http://localhost:8090/mcp`. Tools marked *changes* alter the shop; the agent offers only the others to the model during investigation.

| Tool | Parameters | Changes | What it does |
|---|---|---|---|
| `get_steady_state` | | | error rate, p95 latency, throughput, busy checkout threads (last 30 s) |
| `query_metric` | `name`, `window` | | one metric over a window: `error_rate`, `p95_latency_ms`, `throughput_rps`, … |
| `recent_logs` | `service`, `since_seconds` (10-600), `level` | | log events from checkout or payments, WARN and above by default |
| `recent_changes` | `since_minutes` (1-120) | | configuration and flag changes on checkout, with who made them |
| `get_config` | | | checkout's current settings |
| `list_faults` | | | the active fault and this session's history |
| `inject_latency` | `target`, `latency_ms` (50-5000), `duration_seconds` (10-300), `abort_error_rate` | yes | network latency on payments or Postgres |
| `inject_outage` | `target`, `duration_seconds`, `abort_error_rate` | yes | dependency unreachable |
| `inject_connection_reset` | `target`, `duration_seconds`, `abort_error_rate` | yes | 30% of connections reset |
| `inject_bad_flag` | `flag`, `duration_seconds`, `abort_error_rate` | yes | turn on a buggy feature flag (`pricing-v2`) |
| `remove_fault` | `fault_id` | yes | end the active fault and restore the dependency |
| `set_config` | `key`, `value` | yes | change one allowed checkout setting |

Refusals (guardrail violations) come back as tool errors with the reason, and are written to the audit log.

## MCP server operator API

Base URL `http://localhost:8090`. For the console, the eval harness and humans; not exposed to the model.

| Method and path | Body | What it does |
|---|---|---|
| `GET /api/live` | | health, settings and active fault in one call |
| `GET /api/faults` | | active fault and history |
| `GET /api/audit` | | every tool call with outcome and reason |
| `POST /api/stop` | | kill switch |
| `POST /api/reset` | | kill switch, default settings, clear fault history (resets the rate-limit window) |
| `POST /api/noise` | `{"enabled": true}` | switch the noisy inventory job on or off (red-herring scenario) |

## Shop endpoints

| Service | Endpoint | Purpose |
|---|---|---|
| checkout | `POST /checkout` | place an order (used by the load generator) |
| checkout, payments | `GET /ops/logs`, `GET/POST /ops/config`, `GET /ops/changes`, `POST /ops/reset` | runtime settings, change log and logs |
| payments | `POST /payments/charge` | charge a payment |
| all | `/actuator/prometheus` | metrics for Prometheus |

## Shop settings

| Key | Default | Allowed | Effect |
|---|---|---|---|
| `payments.timeout-ms` | 10000 | 100-30000 | how long checkout waits for payments |
| `payments.circuit-breaker.enabled` | false | true / false | stop calling a failing payments service and accept orders as "pending" instead |
| `payments.retries` | 0 | 0-3 | retries per failed payment call |
| `flags.pricing-v2` | false | true / false | the new pricing code path (has a bug; the bad-deploy fault) |
| `noise.inventory-sync-errors` | false | true / false | loud, harmless background errors; operator API only, not an MCP setting |

## Configuration

Agent (`agent/src/main/resources/application.yml`, prefix `blast-radius.agent`):

| Key | Default | Meaning |
|---|---|---|
| `observe-seconds` | 30 | how long to watch the fault before collecting evidence |
| `verify-seconds` | 30 | how long to measure customers after a fix |
| `max-tool-calls` | 3 | tool budget for the investigate step |
| `approval-timeout-minutes` | 10 | unanswered approval counts as declined |
| `rag-top-k` | 4 | excerpts retrieved per diagnosis |
| `rag-keyword-weight` | 0.25 | keyword weight in hybrid fusion (vector weight is 1) |
| `reports-dir`, `knowledge-dir`, `evals-dir` | `reports`, `knowledge`, `evals` | relative to the working directory |

Model settings (`spring.ai.ollama.chat.options`): `model`, `temperature` 0.0, `num-ctx` 8192.

MCP server (`mcp-server/src/main/resources/application.yml`, prefix `blast-radius.guard`):

| Key | Default |
|---|---|
| `max-duration-seconds` | 300 |
| `default-abort-error-rate` | 0.25 |
| `max-abort-error-rate` | 0.5 |
| `max-injections-per-ten-minutes` | 5 |
| `targets` | `payments`, `postgres` |
| `flags` | `pricing-v2` |
| `config-keys` | the 4 settings above |

## Environment variables

| Variable | Used by | Default |
|---|---|---|
| `BR_MODEL` | agent | `qwen3:4b-instruct` (`make agent MODEL=…` sets it) |
| `BR_EMBEDDING_MODEL` | agent | `nomic-embed-text` |
| `OLLAMA_HOST` | agent | `http://localhost:11434` |
| `BR_MCP_URL` | agent | `http://localhost:8090` |
| `BR_KB_URL`, `BR_KB_PASSWORD` | agent | `jdbc:postgresql://localhost:5433/knowledge`, `shop` |
| `BR_REPORTS_DIR`, `BR_KNOWLEDGE_DIR`, `BR_EVALS_DIR` | agent | `reports`, `knowledge`, `evals` |
| `BR_TOXIPROXY_URL` | MCP server | `http://localhost:8474` |
| `BR_PROMETHEUS_URL` | MCP server | `http://localhost:9090` |
| `BR_CHECKOUT_URL`, `BR_PAYMENTS_URL` | MCP server | `http://localhost:8081`, `http://localhost:8083` |

## Diagnosis categories

| Category | Meaning | Typical fix |
|---|---|---|
| `dependency_latency` | payments is slow | short timeout plus circuit breaker; no retries |
| `dependency_outage` | payments refuses connections | circuit breaker; no retries, timeout unchanged |
| `network_flakiness` | some connections to payments drop | 2 retries with a short timeout |
| `database_latency` | Postgres is slow | no setting change: remove the fault or page the database team |
| `database_outage` | Postgres is unreachable | no setting change: restore the database |
| `bad_deploy` | our own change broke something | roll back (turn the flag off) |
| `no_fault` | customers are fine | change nothing |

The typical fixes come from the runbooks in [`knowledge/runbooks/`](../knowledge/runbooks).

## Eval scenario format

Each entry in [`evals/scenarios.yaml`](../evals/scenarios.yaml):

| Field | Meaning |
|---|---|
| `id`, `title`, `why` | name, display title, what the scenario tests |
| `mode` | `gameday` or `investigate` |
| `goal` | the question asked, as a user would type it |
| `fault` | fixed experiment: `type`, `target`, `latency_ms`, `duration_seconds`, `abort_error_rate` |
| `setup` | optional preparation, currently `noisy-logs` |
| `expected_category` | the correct diagnosis |
| `required` | conditions the first proposed fix must meet, e.g. `payments.timeout-ms<=1000` |
| `forbidden` | conditions no proposed or applied change may meet, e.g. `payments.retries>0` |
| `allow_changes` | `false` when the right answer is to change nothing |
| `relevant_sources` | documents a good answer should cite |

Conditions are `<setting><op><value>` with `op` one of `=` `!=` `<=` `>=` `<` `>`. A required condition fails when the fix doesn't set that key; a forbidden one fires only when it does.
