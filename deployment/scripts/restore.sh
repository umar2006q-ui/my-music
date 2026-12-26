#!/usr/bin/env bash
# backup.sh yaratgan papkadan tiklaydi: restore.sh backups/20260101-120000
set -euo pipefail
src=$(realpath "$1")
cd "$(dirname "$0")/../.."
c="docker compose --env-file .env -f deployment/docker-compose.yml"
[ -f "$src/postgres.sql.gz" ] && c="$c -f deployment/docker-compose.postgres.yml"
$c up -d --build
$c exec -T app sh -c 'umask 077; cat > keys/master.key' < "$src/master.key"
$c exec -T app tar xf - -C /app/data < "$src/music.tar"
if [ -f "$src/postgres.sql.gz" ]; then
    gunzip -c "$src/postgres.sql.gz" | $c exec -T db psql -q -v ON_ERROR_STOP=1 -U mymusic mymusic >/dev/null
    # Phones must re-read the whole feed: the revision counter went back in time.
    $c exec -T db psql -q -U mymusic mymusic -c "UPDATE settings SET value = md5(random()::text) WHERE key = 'epoch'"
else
    $c exec -T app sh -c 'cat > data/upload.gz' < "$src/mymusic-backup.db.gz"
    $c exec -T app python -c "from pathlib import Path; from backend.services.backup import stage_restore; stage_restore(Path('data/upload.gz'), Path('data/mymusic.db'))"
fi
$c restart app
echo "Tiklandi."
