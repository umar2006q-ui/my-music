#!/usr/bin/env bash
# Android sinxronlash kodini haqiqiy backend bilan sinaydi (Telegram o'rnida xotiradagi soxta mijoz).
set -euo pipefail
cd "$(dirname "$0")/../.."
link=$(mktemp)
${PYTHON:-python} -m backend.tests.demo_server "$link" &
server=$!
trap 'kill $server; rm -f "$link"' EXIT
for _ in $(seq 60); do [ -s "$link" ] && break; sleep 1; done
[ -s "$link" ]
cd android
E2E_LINK_FILE=$link ./gradlew :app:testDebugUnitTest --tests '*BackendContractTest' --rerun
grep -q 'skipped="0" failures="0" errors="0"' app/build/test-results/testDebugUnitTest/TEST-uz.mymusic.app.BackendContractTest.xml
