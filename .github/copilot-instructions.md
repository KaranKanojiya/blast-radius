# Copilot instructions: Blast Radius

Full project context (GameDay workflow, repository map, commands, gotchas) is in [AGENTS.md](../AGENTS.md) at the repository root. Read it before larger changes.

Blast Radius lets an AI agent run a chaos-engineering GameDay on a small local shop, with a human approving every change. Java 21, Spring Boot 4.1, Spring AI 2.0, Maven multi-module: `shop/` (target system in Docker), `mcp-server/` (MCP tools plus guardrails, port 8090), `agent/` (fixed workflow, runbook RAG on pgvector, evals, web console on port 8080). Models run locally in Ollama.

Build and test: `make build` or `mvn -B package` (all unit tests, what CI runs), `make start` to run everything, `make eval` for the live scenario evals.

Rules to follow and to check in reviews:

- The model never touches the system directly; every change goes through an MCP tool.
- Guardrails are enforced in code in `mcp-server/.../guard/FaultService.java` (allowlisted targets, one fault at a time, 10-300 s, rate limit, expiry, auto-rollback), never only in prompts. New write tools must respect them.
- Every experiment, fix and refined fix goes through human approval (`ApprovalGate`).
- The workflow order lives in `GameDayService`; prompts in `Prompts`; structured JSON outputs are validated.
- Evals are scored in code (`Scoring`); after changing prompts, retrieval or the workflow, re-run `make eval` and update `evals/RESULTS.md`.
- All data is synthetic; no secrets in code (settings from `BR_*` environment variables).
- Validate external input, escape output in the console, use HTTPS for remote calls.
- Keep `docs/` (especially `docs/SECURITY.md` and `docs/REFERENCE.md`) and `AGENTS.md` in step with behaviour changes.
