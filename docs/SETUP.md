# Setup: prerequisites and running Blast Radius on a Mac

[Docs index](README.md) · [Project README](../README.md)

**On this page:** [1. Prerequisites](#1-prerequisites) · [2. Install](#2-install) · [3. Build, start and verify](#3-build-start-and-verify) · [4. Choosing the model](#4-choosing-the-model) · [5. Corporate networks](#5-corporate-networks) · [6. Troubleshooting](#6-troubleshooting)

This page gets Blast Radius running on any Mac, including company laptops behind a proxy or an internal package mirror. Run `make doctor` at any point: it checks everything below and prints the fix for anything missing.

## 1. Prerequisites

| Tool | Version | Needed for | Install |
|---|---|---|---|
| macOS | 13 or newer, Apple Silicon recommended | everything | n/a |
| Homebrew | any | installing the rest | [brew.sh](https://brew.sh) |
| Java (JDK) | **21+** | building and running the shop, MCP server and agent | `brew install openjdk@21` |
| Maven | 3.8+ | building | `brew install maven` |
| Docker Desktop | with Compose v2, **4 GB+ memory** allocated | the target shop (6 containers) | [docker.com](https://www.docker.com/products/docker-desktop/) |
| Ollama | recent (tested on 0.40) | the chat model and embeddings | `brew install ollama` |
| Chat model | `qwen3:4b-instruct` (2.5 GB) | planning, diagnosis, reports | `ollama pull qwen3:4b-instruct` |
| Embedding model | `nomic-embed-text` (274 MB) | runbook RAG | `ollama pull nomic-embed-text` |

Everything runs locally: about 5.3 GB of RAM in use, so 16 GB of RAM is the practical minimum, and about 6 GB of disk. Measured figures are in the [README](../README.md#minimum-system-requirements). No API key or cloud account is needed.

## 2. Install

```bash
brew install openjdk@21 maven ollama
# brew prints a PATH line for openjdk@21; add it to ~/.zshrc, for example:
echo 'export PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH"' >> ~/.zshrc && source ~/.zshrc

brew services start ollama        # or run `ollama serve` in a separate terminal
ollama pull qwen3:4b-instruct
ollama pull nomic-embed-text
```

Install Docker Desktop separately, start it, and in **Settings → Resources** give it at least 4 GB of memory.

Use `qwen3:4b-instruct`, not plain `qwen3:4b`: the plain tag now resolves to a thinking-only build whose reasoning can't be switched off, which makes each model call take 30-80 s instead of about 3 s.

## 3. Build, start and verify

```bash
git clone https://github.com/KaranKanojiya/blast-radius.git
cd blast-radius
make doctor      # everything green?
make start       # builds (with unit tests), starts the shop, then the MCP server, then the agent
make status      # 6 containers running, mcp-server up, agent up, ollama up
open http://localhost:8080
```

The first `make start` takes a few minutes: Maven downloads dependencies, Docker builds the shop image, and the agent embeds the 18 knowledge documents into pgvector (about 3 s, then only when they change).

| Command | What it does |
|---|---|
| `make start` / `make stop` | MCP server and agent in the background (logs in `.run/`); `stop` leaves the shop running |
| `make mcp`, then `make agent` | the same two processes in the foreground, in two terminals, to watch their logs; start the MCP server first |
| `make down` | stop and remove the shop containers |
| `make reset` | remove every fault and restore the shop's default settings |
| `make rag-eval` | retrieval quality for vector, keyword and hybrid search |
| `make eval` | the scenario evals, live, about 20 minutes; see [evals/RESULTS.md](../evals/RESULTS.md) |

The full list of commands, APIs and settings is in [REFERENCE.md](REFERENCE.md).

## 4. Choosing the model

| Option | How | Notes |
|---|---|---|
| Default | `make start` | `qwen3:4b-instruct` on Ollama at `http://localhost:11434` |
| Another Ollama model | `make start MODEL=qwen3:8b` (or `make agent MODEL=…`) | needs structured JSON output and tool calling; larger models need more memory |
| Ollama on another machine | `OLLAMA_HOST=https://gpu-box.example.com make agent` | put remote Ollama behind HTTPS |
| Another embedding model | `BR_EMBEDDING_MODEL=<name>` | must produce 768-dimension vectors, or change `spring.ai.vectorstore.pgvector.dimensions` and drop the `kb_chunks` table |

The first model call after a restart can take 10-30 s while Ollama loads the model into memory.

## 5. Corporate networks

Company laptops often route traffic through a proxy, rewrite TLS with a company certificate, or require an internal package mirror (for example Artifactory or Nexus). Blast Radius needs the network only during setup: the Maven build, the Docker image pulls and `ollama pull`. Running the shop, the agent and the evals is entirely local.

### Maven

Maven reads `~/.m2/settings.xml`. Behind a mirror, add one entry like this (keep credentials in `settings.xml` or the environment, never in this repository):

```xml
<mirrors>
  <mirror>
    <id>company-mirror</id>
    <mirrorOf>*</mirrorOf>
    <url>https://<your-mirror>/maven-central</url>
  </mirror>
</mirrors>
```

If the mirror is reachable only on VPN, connect for the first build, then build offline from the local cache:

```bash
make build MVN_FLAGS="-B -q -o"     # -o = offline, uses ~/.m2/repository only
```

### Docker images

The shop pulls `eclipse-temurin:21-jre`, `pgvector/pgvector:pg16`, `ghcr.io/shopify/toxiproxy` and `prom/prometheus`. If Docker Hub is blocked, set your company's registry mirror in **Docker Desktop → Settings → Docker Engine** (`"registry-mirrors": ["https://<your-registry-mirror>"]`), and add the company root certificate to the macOS keychain so Docker trusts it. Proxy settings go in **Settings → Resources → Proxies**.

### Ollama

`ollama pull` uses `HTTPS_PROXY` from the environment the Ollama server runs in. For `brew services`, set it with `launchctl setenv HTTPS_PROXY http://proxy:port`, then `brew services restart ollama`.

### Proxies and localhost

If you set `HTTP_PROXY`, also set `NO_PROXY=localhost,127.0.0.1` so calls between the agent, the MCP server, the shop and Ollama on your own machine don't go through the proxy.

## 6. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `make status` shows `agent: down` right after `make start` | the agent can't reach the MCP server, Postgres or Ollama at startup | check `.run/agent.log`; start the MCP server before the agent; `make status` |
| Agent log: `Connection refused` to `localhost:8090` | MCP server not running | `make mcp` (or `make start`), then restart the agent |
| Agent log: `model "nomic-embed-text" not found` | embedding model not pulled | `ollama pull nomic-embed-text`; the console shows "Runbooks unavailable" until then |
| `Could not resolve dependencies` | no route to Maven Central or your mirror | VPN, a mirror in `settings.xml`, or `-o` with a warm cache |
| Port 5433, 8080-8083, 8090, 8474 or 9090 already in use | another process on that port | `lsof -nP -iTCP:<port> -sTCP:LISTEN`, stop it, or change the port in `infra/docker-compose.yml` / `application.yml` |
| Checkout container keeps restarting | Docker has too little memory | give Docker Desktop 4 GB or more |
| Model calls take 30-80 s | the thinking-only `qwen3:4b` build | use `qwen3:4b-instruct` |
| "only one fault at a time" or "rate limit" | a fault from an earlier run is active, or 5 injections in 10 minutes | **Reset shop** in the console, or `make reset` |
| Timeline stops updating in the browser | browser tab asleep or network dropped | reload the page; the timeline is replayed from the server |
| `NoClassDefFoundError` when starting | a rebuild replaced the jar while it was starting | stop everything, `make build`, then start again |
