# Glossary

[Project README](../README.md) · [Console walkthrough](CONSOLE.md)

Every technology and term used in Blast Radius, in plain words, with where it shows up in this project.

**Sections:** [Chaos engineering and reliability](#chaos-engineering-and-reliability) · [Metrics and observability](#metrics-and-observability) · [AI and LLMs](#ai-and-llms) · [RAG and retrieval](#rag-and-retrieval) · [MCP](#mcp) · [Platform and tooling](#platform-and-tooling)

## Chaos engineering and reliability

| Term | What it means | In this project |
|---|---|---|
| **Chaos engineering** | Breaking parts of a system on purpose, under control, to learn how it fails before real incidents do | the whole project |
| **GameDay** | A planned chaos exercise: pick one failure, inject it, watch customers, fix, verify, write it up | one run of the agent |
| **Blast radius** | How much of the system (and how many customers) a failure or experiment can affect | the project name; guardrails keep it small |
| **Fault injection** | Deliberately introducing a failure (latency, outage, errors) | `inject_latency`, `inject_outage`, `inject_connection_reset`, `inject_bad_flag` |
| **Toxiproxy** | A network proxy from Shopify that sits between services and can add "toxics" on command | between checkout and payments, and checkout and Postgres |
| **Toxic** | A Toxiproxy fault: `latency` adds delay, `reset_peer` tears down connections; disabling a proxy simulates an outage | created and removed by the MCP server |
| **Steady state** | What "normal" looks like, measured before an experiment: error rate, p95 latency, throughput | `get_steady_state`, first step of every GameDay |
| **Hypothesis** | The expected outcome of an experiment, stated so it can be proven wrong | part of the experiment plan |
| **Abort threshold** | The customer error rate at which an experiment must stop | `abort_error_rate`, 0.1-0.5 |
| **Auto-rollback** | The MCP server removing a fault by itself when errors stay above the abort threshold on two checks in a row | the watchdog in `FaultService` |
| **Kill switch** | One action that stops everything immediately | **Stop GameDay** button, `POST /api/stop` |
| **Guardrail** | A rule enforced in code that the model cannot override | allowlisted targets, one fault at a time, 10-300 s, rate limit, auto-expiry |
| **Timeout** | The longest a caller waits for a response before giving up | `payments.timeout-ms` (default 10,000) |
| **Retry with backoff** | Trying a failed call again after a growing pause (100, 200, 400 ms here); helps transient errors, hurts latency | `payments.retries` |
| **Circuit breaker** | After repeated failures, stop calling a dependency for a while and fail fast instead | `payments.circuit-breaker.enabled`: opens after 5 failures, for 10 s |
| **Fallback** | What to do instead when a dependency fails | orders stored as `pending`, charged later |
| **Degraded mode** | Customers are served, but with reduced function | "Impact contained in degraded mode" verdict |
| **Thread pool exhaustion** | Every worker thread is busy waiting, so new requests queue and time out | checkout's 40 Tomcat threads during payments latency |
| **Connection pool** | A fixed set of reusable database connections; HikariCP is the Java implementation used here | 10 connections; `db_pool_pending` shows queueing |
| **Feature flag** | A switch that turns code paths on or off without a deploy | `flags.pricing-v2`; turning it on simulates a bad deploy |
| **Root cause** | The underlying reason for a failure, not just its symptom | the diagnosis's `rootCause` |
| **Runbook** | Step-by-step guidance for handling a known kind of problem | `knowledge/runbooks/` |
| **Postmortem / incident write-up** | A record of a past incident: what happened, why, what fixed it, lessons | `knowledge/incidents/` |
| **Red herring** | A signal that looks alarming but isn't the problem | noisy `inventory-sync` errors with healthy customers |
| **Human-in-the-loop** | A person approves before an automated system acts | Approve / Decline cards for the plan and every fix |

## Metrics and observability

| Term | What it means | In this project |
|---|---|---|
| **Error rate** | Share of customer requests that failed | `error_rate`, from the load generator |
| **p95 latency** | 95% of requests were faster than this | `p95_latency_ms` |
| **Throughput** | Requests handled per second | `throughput_rps`, about 25/s |
| **Prometheus** | An open-source metrics database that scrapes services every few seconds | scrapes checkout, payments and loadgen every 5 s |
| **PromQL** | Prometheus's query language | the MCP server's named queries; the model never writes PromQL |
| **Micrometer** | The Java library that records application metrics | timers and counters in the shop |
| **Spring Boot Actuator** | Built-in endpoints for health and metrics in Spring Boot apps | `/actuator/health`, `/actuator/prometheus` |
| **Histogram / percentile** | Buckets of measurements from which p95 is calculated | `histogram_quantile(0.95, …)` |
| **Evidence pack** | The standard set of metrics, logs and changes collected while the fault is active | the "Evidence collected" step |
| **Audit log** | A record of every action and decision | MCP server `/api/audit` |

## AI and LLMs

| Term | What it means | In this project |
|---|---|---|
| **LLM** | Large language model: predicts text, used through an API | the agent's reasoning |
| **Ollama** | Runs open models locally and serves them over HTTP | `localhost:11434` |
| **qwen3:4b-instruct** | Alibaba's Qwen3 model, 4 billion parameters, instruct build (answers directly) | default chat model |
| **Thinking model** | A model that writes long internal reasoning first; the plain `qwen3:4b` tag is one, at 30-80 s per call | why the default is the instruct build |
| **Token** | The unit models read and bill: roughly 4 characters of English | counted per call in the console and reports |
| **Prompt / completion tokens** | Tokens sent to the model / tokens it generates | "6,092 prompt + 1,039 completion" |
| **Context window** | How much text a model can consider at once | `num-ctx: 8192` |
| **Temperature** | Randomness of the output; 0 makes runs as repeatable as possible | 0.0 everywhere |
| **System prompt** | Standing instructions the model must follow | `Prompts.java` |
| **Structured output** | Asking the model for JSON matching a schema, then validating it | experiment plan and diagnosis |
| **Tool calling** | The model asks the host to run a function and gets the result back | read-only MCP tools during investigation |
| **Agent** | A model that works in steps, calling tools until the task is done | the GameDay agent |
| **Workflow vs agent** | Here the steps are fixed in code and the model reasons inside each, so a small model can't skip approvals | `GameDayService` |
| **Spring AI** | Spring's library for LLM apps: chat clients, tool calling, vector stores, MCP | version 2.0 |
| **ChatClient** | Spring AI's fluent API for sending prompts and getting replies | every model call |
| **Hallucination** | A model stating something false as fact | why citations are checked and evidence is collected first |
| **Eval** | A repeatable test of AI output quality against known answers | `make rag-eval` for retrieval; `make eval` for 4 GameDay scenarios with and without runbooks |
| **Baseline** | The comparison run without the change being tested | runs with **Use runbooks** off |

## RAG and retrieval

| Term | What it means | In this project |
|---|---|---|
| **RAG** | Retrieval-augmented generation: look up relevant documents and give them to the model with the question | runbook excerpts in the diagnosis prompt |
| **Knowledge base / corpus** | The documents retrieval searches | 18 files in `knowledge/` |
| **Chunking** | Splitting documents into pieces small enough to retrieve precisely | one chunk per `##` section: 78 chunks |
| **Embedding** | A list of numbers representing a text's meaning; similar texts get similar numbers | 768 numbers per chunk |
| **nomic-embed-text** | An open embedding model, run by Ollama | creates the embeddings |
| **Vector database** | A store that finds the embeddings closest to a query's | pgvector |
| **pgvector** | A PostgreSQL extension for storing and searching embeddings | table `kb_chunks` in the `knowledge` database |
| **HNSW** | A fast approximate nearest-neighbour index | pgvector index type |
| **Cosine similarity** | How closely two embeddings point in the same direction | the vector distance used |
| **Full-text search** | Keyword search with stemming; in Postgres via `tsvector` and `tsquery` | keyword half of hybrid search |
| **Hybrid search** | Combining vector (meaning) and keyword (exact terms) search | default retrieval |
| **Reciprocal rank fusion (RRF)** | Merging ranked lists by summing 1/(60 + rank); weights adjust each list's influence | keyword weight 0.25, chosen by eval |
| **Top-k** | How many results to keep | 4 excerpts per diagnosis |
| **Parent-document / section expansion** | After retrieving a small chunk, also adding related text from the same document that the query didn't match | the fix section of each of the top 2 runbooks is added |
| **Baseline arm** | The comparison run without the feature being measured | evals without runbooks |
| **Citation** | The id of the excerpt a claim is based on; only retrieved ids are kept | `runbooks/dependency-latency.md#fix` |
| **Recall@k** | Share of the relevant documents found in the top k results | 0.938 at k = 5 |
| **Hit@1** | Share of queries whose first result is relevant | 0.938 |
| **MRR** | Mean reciprocal rank: 1/position of the first relevant result, averaged | 0.969 |
| **Labelled queries** | Test questions with their known relevant documents | `knowledge/eval/retrieval-queries.yaml` |

## MCP

| Term | What it means | In this project |
|---|---|---|
| **MCP** | Model Context Protocol: an open standard for connecting AI apps to tools and data | agent ↔ Blast Radius server |
| **MCP server** | The program that offers tools | `mcp-server/`, port 8090 |
| **MCP client / host** | The AI app side that connects to servers and calls their tools | the agent |
| **Tool** | A function a server exposes, with a name, description and input schema | 12 tools: observe, inject, remediate |
| **Streamable HTTP** | MCP's HTTP transport | `http://localhost:8090/mcp` |
| **Tool annotations / "[changes the system]"** | Descriptions that tell the host which tools change things | only read-only tools are given to the model |

## Platform and tooling

| Term | What it means | In this project |
|---|---|---|
| **Java 21 / Spring Boot 4.1** | The language and framework for all three services | `shop/`, `mcp-server/`, `agent/` |
| **Maven multi-module** | One build for several related projects | root `pom.xml` |
| **Docker Compose** | Runs several containers together from one file | `infra/docker-compose.yml` |
| **PostgreSQL** | The relational database | shop orders, and the knowledge base |
| **Tomcat** | The web server inside Spring Boot | 40 threads in checkout |
| **Server-Sent Events (SSE)** | A one-way stream of events from server to browser | the live timeline |
| **Load generator** | A program sending steady traffic, measuring what customers experience | `loadgen` profile, 25 requests/s |
| **Headless Chrome** | Chrome without a window, used for screenshots | images in `docs/images/` |
