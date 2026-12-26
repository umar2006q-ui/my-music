#!/usr/bin/env bash
# Serverni oxirgi versiyaga yangilaydi; baza migratsiyasi ishga tushganda o'zi bajariladi.
set -euo pipefail
cd "$(dirname "$0")/../.."
git pull --ff-only
docker compose --env-file .env -f deployment/docker-compose.yml up -d --build
