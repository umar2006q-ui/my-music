#!/usr/bin/env bash
# To'liq zaxira: baza, musiqa fayllari va shifrlash kaliti (master.key ni alohida joyda saqlang).
set -euo pipefail
cd "$(dirname "$0")/../.."
c=deployment/scripts/compose.sh
out=${1:-backups}/$(date +%Y%m%d-%H%M%S)
umask 077
mkdir -p "$out"
if grep -q '^POSTGRES_PASSWORD=.' .env; then
    $c exec -T db pg_dump -U mymusic --clean --if-exists mymusic | gzip > "$out/postgres.sql.gz"
else
    $c exec -T app python -c "from pathlib import Path; from backend.services.backup import create; create(Path('data/mymusic.db'), Path('data/backup.db.gz'))"
    $c exec -T app cat data/backup.db.gz > "$out/mymusic-backup.db.gz"
fi
$c exec -T app tar cf - -C /app/data music > "$out/music.tar"
$c exec -T app cat keys/master.key > "$out/master.key"
echo "Zaxira: $out"
