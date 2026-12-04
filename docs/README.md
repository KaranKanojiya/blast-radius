# Blast Radius documentation

| Doc | Read it when | Time |
|---|---|---|
| [CONCEPTS.md](CONCEPTS.md) | you are new to the project: what a GameDay is, the pieces, one run end to end, what the model decides and what code decides | 5 min |
| [SETUP.md](SETUP.md) | you want to run it: prerequisites, install, model choices, corporate networks, troubleshooting | 10 min |
| [CONSOLE.md](CONSOLE.md) | you want to use the web console: a full GameDay step by step with screenshots | 10 min |
| [GLOSSARY.md](GLOSSARY.md) | you meet an unfamiliar term or technology (GameDay, Toxiproxy, circuit breaker, RAG, pgvector, RRF, MCP…) | lookup |
| [REFERENCE.md](REFERENCE.md) | you need a command, endpoint, MCP tool, setting, environment variable or the eval scenario format | lookup |
| [ARCHITECTURE.md](ARCHITECTURE.md) | you want the component design, the workflow, how RAG and the live timeline work, and the design decisions with trade-offs | 10 min |
| [SECURITY.md](SECURITY.md) | you want the threat model and the map from each guardrail to code and test | 10 min |
| [../evals/RESULTS.md](../evals/RESULTS.md) | you want the measured results: 4 scenarios, with and without runbooks | 3 min |

**First time:** CONCEPTS → SETUP → `make start` → CONSOLE.

**Preparing to explain the project:** CONCEPTS (the fire-drill analogy) → ARCHITECTURE (design decisions) → SECURITY (guardrails) → eval results.
