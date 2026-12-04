#!/usr/bin/env bash
# Checks every prerequisite for Blast Radius and says how to fix what is missing.
# Safe to run any time; it changes nothing.
set -uo pipefail

cd "$(dirname "$0")/.."
ok=0; warn=0; fail=0
pass() { printf '  \033[32m✓\033[0m %s\n' "$1"; ok=$((ok+1)); }
soft() { printf '  \033[33m!\033[0m %s\n      → %s\n' "$1" "$2"; warn=$((warn+1)); }
hard() { printf '  \033[31m✗\033[0m %s\n      → %s\n' "$1" "$2"; fail=$((fail+1)); }

echo "System"
if [[ "$(uname -s)" == "Darwin" ]]; then
  pass "macOS $(sw_vers -productVersion) on $(uname -m)"
  mem_gb=$(( $(sysctl -n hw.memsize) / 1073741824 ))
  if [[ $mem_gb -ge 16 ]]; then pass "${mem_gb} GB RAM"; else soft "${mem_gb} GB RAM" "16 GB is the practical minimum (model 3.9 GB + shop 1.1 GB + macOS)"; fi
else soft "Not macOS ($(uname -s))" "Linux works too; the docs assume macOS + Homebrew"; fi
free_gb=$(df -g . 2>/dev/null | awk 'NR==2 {print $4}')
if [[ -n "$free_gb" && "$free_gb" -ge 6 ]]; then pass "${free_gb} GB free disk"; elif [[ -n "$free_gb" ]]; then soft "${free_gb} GB free disk" "about 6 GB is needed (images, model, Maven cache)"; fi

echo "Java and Maven"
if command -v java >/dev/null 2>&1; then
  jv=$(java -version 2>&1 | head -1 | sed -E 's/.*version "([0-9]+).*/\1/')
  if [[ "$jv" =~ ^[0-9]+$ && "$jv" -ge 21 ]]; then pass "Java $jv"; else hard "Java $jv is too old" "brew install openjdk@21 (then follow brew's PATH hint)"; fi
else hard "java not found" "brew install openjdk@21"; fi
if command -v mvn >/dev/null 2>&1; then pass "$(mvn -v 2>/dev/null | head -1)"; else hard "mvn not found" "brew install maven"; fi
if [[ -f agent/target/agent.jar && -f mcp-server/target/mcp-server.jar ]]; then pass "agent and MCP server built"; else soft "not built yet" "make build (make start also builds)"; fi

echo "Docker"
if command -v docker >/dev/null 2>&1; then
  pass "$(docker --version)"
  if docker info >/dev/null 2>&1; then
    pass "Docker engine running"
    dmem=$(( $(docker info --format '{{.MemTotal}}' 2>/dev/null || echo 0) / 1073741824 ))
    if [[ $dmem -ge 4 ]]; then pass "Docker has ${dmem} GB memory"; else soft "Docker has ${dmem} GB memory" "Docker Desktop → Settings → Resources: 4 GB or more"; fi
    if docker compose version >/dev/null 2>&1; then pass "Compose v2"; else hard "docker compose not available" "update Docker Desktop"; fi
  else hard "Docker engine not running" "start Docker Desktop"; fi
else hard "docker not found" "install Docker Desktop"; fi

echo "Ollama and models"
CHAT="${BR_MODEL:-${MODEL:-qwen3:4b-instruct}}"
EMBED="${BR_EMBEDDING_MODEL:-nomic-embed-text}"
if command -v ollama >/dev/null 2>&1; then
  pass "ollama installed"
  host="${OLLAMA_HOST:-http://localhost:11434}"; [[ "$host" == http* ]] || host="http://$host"
  if tags=$(curl -s --max-time 3 "$host/api/tags"); then
    pass "Ollama answering at $host"
    if grep -q "\"$CHAT\"" <<<"$tags"; then pass "chat model $CHAT downloaded"; else hard "chat model $CHAT not downloaded" "ollama pull $CHAT"; fi
    if grep -q "\"$EMBED\(:latest\)\?\"" <<<"$tags"; then pass "embedding model $EMBED downloaded"; else hard "embedding model $EMBED not downloaded" "ollama pull $EMBED"; fi
  else hard "Ollama is not running" "brew services start ollama   (or run: ollama serve)"; fi
else hard "ollama not found" "brew install ollama"; fi

echo "Ports (free, or already used by Blast Radius)"
for p in 5433 8080 8081 8082 8083 8090 8474 9090; do
  owner=$(lsof -nP -iTCP:$p -sTCP:LISTEN 2>/dev/null | awk 'NR==2 {print $1}')
  if [[ -z "$owner" ]]; then pass "port $p free"
  elif [[ "$owner" == java || "$owner" == com.docke* || "$owner" == docker* ]]; then pass "port $p in use by $owner (probably Blast Radius)"
  else soft "port $p in use by $owner" "stop it, or change the port in infra/docker-compose.yml / application.yml"; fi
done

echo
echo "Result: $ok ok, $warn to check, $fail blocking"
[[ $fail -eq 0 ]]
