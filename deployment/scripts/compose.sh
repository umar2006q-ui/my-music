#!/usr/bin/env bash
# docker compose shu loyihaning sozlamalari bilan. Masalan: compose.sh logs --tail 100 app
set -euo pipefail
cd "$(dirname "$0")/../.."
files=(-f deployment/docker-compose.yml)
if grep -q '^POSTGRES_PASSWORD=.' .env; then files+=(-f deployment/docker-compose.postgres.yml); fi
exec docker compose --env-file .env "${files[@]}" "$@"
