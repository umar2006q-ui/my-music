#!/usr/bin/env bash
# Yangi Ubuntu/Debian VPS uchun: Docker o'rnatadi, .env so'raydi va hammasini ishga tushiradi.
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || curl -fsSL https://get.docker.com | sh
if [ ! -f .env ]; then
    read -rsp "Bot tokeni (@BotFather): " token; echo
    read -rp "Telegram ID raqamingiz (@userinfobot): " owner
    ip=$(curl -fsS4 https://api.ipify.org)
    read -rp "Domen [${ip//./-}.sslip.io]: " domain
    (umask 077; sed -e "s|^BOT_TOKEN=.*|BOT_TOKEN=$token|" -e "s|^OWNER_ID=.*|OWNER_ID=$owner|" \
        -e "s|^DOMAIN=.*|DOMAIN=${domain:-${ip//./-}.sslip.io}|" .env.example > .env)
fi
docker compose --env-file .env -f deployment/docker-compose.yml up -d --build
echo "Tayyor. Telegramda botingizga /start yuboring."
