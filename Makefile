# Blast Radius: run `make help` for the list of targets.
SHELL     := /bin/bash
MVN       ?= mvn
MVN_FLAGS ?= -B -q
COMPOSE   := docker compose -f infra/docker-compose.yml
MODEL     ?= qwen3:4b-instruct

.PHONY: help build test up down mcp agent start stop status reset logs

help:  ## show this help
	@grep -E '^[a-z-]+:.*##' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  make %-8s %s\n", $$1, $$2}'

build:  ## build all modules (runs unit tests)
	$(MVN) $(MVN_FLAGS) package

test:  ## unit tests only
	$(MVN) $(MVN_FLAGS) test

up: build  ## start the target shop: postgres, toxiproxy, payments, checkout, loadgen, prometheus
	$(COMPOSE) up -d --build
	@echo "shop is up: checkout http://localhost:8081, prometheus http://localhost:9090"

down:  ## stop the shop and remove its containers
	$(COMPOSE) down

mcp:  ## run the Blast Radius MCP server (foreground, port 8090)
	java -jar mcp-server/target/mcp-server.jar

agent:  ## run the GameDay agent and web UI (foreground, port 8080); needs the MCP server and Ollama
	BR_MODEL=$(MODEL) java -jar agent/target/agent.jar

start: up  ## everything in the background: shop, MCP server, then agent
	@mkdir -p .run
	@nohup java -jar mcp-server/target/mcp-server.jar > .run/mcp.log 2>&1 & echo $$! > .run/mcp.pid
	@for i in $$(seq 1 30); do curl -sf localhost:8090/actuator/health >/dev/null && break; sleep 1; done
	@BR_MODEL=$(MODEL) nohup java -jar agent/target/agent.jar > .run/agent.log 2>&1 & echo $$! > .run/agent.pid
	@for i in $$(seq 1 30); do curl -sf localhost:8080/actuator/health >/dev/null && break; sleep 1; done
	@echo "open http://localhost:8080  (logs in .run/)"

stop:  ## stop the agent and MCP server started by `make start` (the shop keeps running; `make down` stops it)
	-@kill $$(cat .run/agent.pid 2>/dev/null) 2>/dev/null; rm -f .run/agent.pid
	-@kill $$(cat .run/mcp.pid 2>/dev/null) 2>/dev/null; rm -f .run/mcp.pid

status:  ## what is running
	@$(COMPOSE) ps --format '{{.Service}}: {{.State}}'
	@curl -sf localhost:8090/actuator/health >/dev/null && echo "mcp-server: up" || echo "mcp-server: down"
	@curl -sf localhost:8080/actuator/health >/dev/null && echo "agent: up" || echo "agent: down"
	@curl -sf localhost:11434/api/tags >/dev/null && echo "ollama: up" || echo "ollama: down (brew services start ollama)"

reset:  ## remove all faults and restore the shop's defaults
	curl -s -X POST localhost:8090/api/reset >/dev/null && echo "shop reset"

logs:  ## follow the agent and MCP server logs
	tail -f .run/*.log
