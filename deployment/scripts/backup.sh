#!/usr/bin/env bash
# To'liq zaxira: baza, musiqa fayllari va shifrlash kaliti. Kalit alohida arxivda: uni boshqa joyda saqlang.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=${1:-backups}/$(date +%Y%m%d-%H%M%S)
umask 077
mkdir -p "$out"
c="docker compose --env-file .env -f deployment/docker-compose.yml"
if grep -q '^POSTGRES_PASSWORD=.' .env; then
    c="$c -f deployment/docker-compose.postgres.yml"
    $c exec -T db pg_dump -U mymusic --clean --if-exists mymusic | gzip > "$out/postgres.sql.gz"
    $c exec -T app tar cf - -C /app/data music > "$out/music.tar"
else
    $c exec -T app python -c "from pathlib import Path; from backend.services.backup import create; create(Path('data/mymusic.db'), Path('data/backup.db.gz'))"
    $c exec -T app cat data/backup.db.gz > "$out/mymusic-backup.db.gz"
    $c exec -T app tar cf - -C /app/data music > "$out/music.tar"
fi
$c exec -T app cat keys/master.key > "$out/master.key"
echo "Zaxira: $out"
