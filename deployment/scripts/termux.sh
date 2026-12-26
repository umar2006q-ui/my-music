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
    # Found anywhere in the input: a phone keyboard easily adds a stray letter before the paste.
    until [[ ${input:-} =~ [0-9]{6,}:[A-Za-z0-9_-]{35} ]]; do
        [ -z "${input+x}" ] || echo "Bu token emas: ${#input} ta belgi keldi. Token 123456789:AAE... ko'rinishida bo'ladi."
        read -rsp "Bot tokeni (joylang va Enter bosing, ekranda ko'rinmaydi): " input; echo
    done
    token=${BASH_REMATCH[0]}; echo "Token qabul qilindi."
    until [[ ${owner:-} =~ ^[0-9]+$ ]]; do read -rp "Telegram ID raqamingiz (@userinfobot): " owner; done
    (umask 077; printf '%s\n' "BOT_TOKEN=$token" "OWNER_ID=$owner" \
        "PUBLIC_URL=http://127.0.0.1:8000" "API_HOST=127.0.0.1" > .env)
fi
echo "Kutubxonalar tekshirilmoqda. Birinchi safar sekin internetda 10-20 daqiqa ketishi mumkin, oynani yopmang."
[ -x .venv/bin/pip ] || python3 -m venv .venv  # pip comes last, so an interrupted venv is built again
.venv/bin/pip install --disable-pip-version-check -r requirements.txt || .venv/bin/python -c "import telethon, aiogram, fastapi, psycopg"
trap 'exit 0' INT TERM
echo "Server ishlayapti. Botga /start yuboring. To'xtatish: Ctrl+C. Bu oynani yopmang."
until .venv/bin/python -m backend.main; do echo "Server to'xtadi, 10 soniyadan keyin qayta ishga tushadi."; sleep 10; done
