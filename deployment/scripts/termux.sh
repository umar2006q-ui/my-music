#!/usr/bin/env bash
# Serverni telefonning o'zida, Termux'da ishga tushiradi: Docker o'rniga proot ichidagi Ubuntu.
# Birinchi safar o'rnatadi, keyingi safar yangilab ishga tushiradi: bash my-music.sh
set -euo pipefail
repo=https://github.com/umar2006q-ui/my-music

if [ "${1:-}" != server ]; then
    command -v proot-distro >/dev/null || { pkg update -y && pkg install -y proot-distro; }
    proot-distro login ubuntu -- true 2>/dev/null || proot-distro install ubuntu:24.04
    termux-wake-lock || true
    exec proot-distro login ubuntu -- bash -euc "
        command -v git >/dev/null && python3 -c 'import ensurepip' 2>/dev/null ||
            { export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y --no-install-recommends git ca-certificates python3-venv; } </dev/null
        cd /root
        if [ -d my-music ]; then git -C my-music pull --ff-only || echo 'Yangilab bolmadi, bor versiya ishlaydi.'
        else git clone --depth 1 $repo my-music; fi
        exec bash my-music/deployment/scripts/termux.sh server"
fi

cd "$(dirname "$0")/../.."
exec 9> .termux.lock
flock -n 9 || { echo "Server allaqachon ishlayapti."; exit 1; }
if [ ! -f .env ]; then
    until [[ ${token:-} =~ ^[0-9]+:[A-Za-z0-9_-]{30,}$ ]]; do read -rsp "Bot tokeni (@BotFather, yozganda ko'rinmaydi): " token; echo; done
    until [[ ${owner:-} =~ ^[0-9]+$ ]]; do read -rp "Telegram ID raqamingiz (@userinfobot): " owner; done
    (umask 077; printf '%s\n' "BOT_TOKEN=$token" "OWNER_ID=$owner" \
        "PUBLIC_URL=http://127.0.0.1:8000" "API_HOST=127.0.0.1" > .env)
fi
[ -x .venv/bin/python ] || python3 -m venv .venv
.venv/bin/pip install -q --disable-pip-version-check -r requirements.txt || .venv/bin/python -c "import telethon, aiogram, fastapi, psycopg"
trap 'exit 0' INT TERM
echo "Server ishlayapti. Botga /start yuboring. To'xtatish: Ctrl+C. Bu oynani yopmang."
until .venv/bin/python -m backend.main; do echo "Server to'xtadi, 10 soniyadan keyin qayta ishga tushadi."; sleep 10; done
