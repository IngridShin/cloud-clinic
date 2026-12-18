#!/usr/bin/env bash
# Local synthetic training environment for macOS/Linux with Docker Compose.
set -euo pipefail
cd "$(dirname "$0")"
mode=ai
case "${1:-}" in
  '') ;;
  --no-ai) mode=noai ;;
  -h|--help) printf '%s\n' 'Usage: ./Start-Clinic.sh [--no-ai]'; exit 0 ;;
  *) printf '%s\n' 'Usage: ./Start-Clinic.sh [--no-ai]' >&2; exit 2 ;;
esac
if [[ $# -gt 1 ]]; then printf '%s\n' 'Too many arguments.' >&2; exit 2; fi
docker compose version >/dev/null || { echo 'Docker with Compose is required.' >&2; exit 1; }
if [[ ! -e .env ]]; then
  random_hex() { od -An -N 24 -tx1 /dev/urandom | tr -d '[:space:]'; }
  demo="$(random_hex)"
  (umask 077; set -C; printf '%s\n' "CLINIC_DB_PASSWORD=$(random_hex)" "CLINIC_ROOT_PASSWORD=$(random_hex)" "CLINIC_DEMO_PASSWORD=$demo" 'CLINIC_WEB_PORT=8092' 'CLINIC_AI_THRESHOLD=0.90' 'CLINIC_AI_TIMEOUT_MS=3000' > .env)
  echo "Local demo login password: $demo"
else
  echo 'Keeping .env; use its CLINIC_DEMO_PASSWORD to sign in.'
fi
if [[ "$mode" == noai ]]; then
  export CLINIC_AI_ENABLED=false
  docker compose up --build -d
else
  export CLINIC_AI_ENABLED=true
  docker compose --profile ai up --build -d
  ol=(docker compose --profile ai exec -T ollama)
  ready=0
  for ((i=0;i<30;++i)); do
    if "${ol[@]}" ollama list >/dev/null 2>&1; then ready=1; break; fi
    sleep 1
  done
  if [[ "$ready" != 1 ]]; then echo 'Ollama did not start. Retry or use --no-ai.' >&2; exit 1; fi
  manifest=/root/.ollama/models/manifests/registry.ollama.ai/library/qwen3/4b-instruct
  if ! "${ol[@]}" test -f "$manifest"; then
    echo 'First model download (~2.5 GB).'
    "${ol[@]}" ollama pull qwen3:4b-instruct || { echo 'Model download failed. Retry or use --no-ai.' >&2; exit 1; }
  fi
  expected=0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0
  hashline="$("${ol[@]}" sha256sum "$manifest" || true)"
  if [[ "${hashline%% *}" != "$expected" ]]; then
    export CLINIC_AI_ENABLED=false
    docker compose up -d backend
    echo 'Model digest mismatch. AI disabled; manual and outpatient workflows remain available.' >&2; exit 1
  fi
  docker compose exec -T backend java -Dloader.main=clinic.triage.Prewarm -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher || echo 'Warm-up not confirmed; cold/time-limited requests can fall back to manual selection.' >&2
fi
port="${CLINIC_WEB_PORT:-$(sed -n 's/^CLINIC_WEB_PORT=\([0-9][0-9]*\).*$/\1/p' .env | head -n 1)}"
base="http://localhost:${port:-8092}"
if command -v curl >/dev/null; then
  for ((i=0;i<40;++i)); do
    if curl --noproxy '*' --max-time 3 -fsS "$base/api/v1/ready" 2>/dev/null | grep -Eq '"code"[[:space:]]*:[[:space:]]*"OK"'; then
      echo "Ready: $base  (see docs/COMPLETE.md)"; exit 0
    fi
    sleep 2
  done
fi
echo "Containers started; open $base after the backend is ready. Check: docker compose logs --tail 60 backend mysql"
