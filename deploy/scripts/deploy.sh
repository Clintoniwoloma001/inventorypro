#!/usr/bin/env bash
# Sends the code to the server and (re)starts InventryPro there. Run from the repository root on your computer:
#   deploy/scripts/deploy.sh inventrypro@203.0.113.10
# The server builds the images itself (your computer may be ARM, the server x86). Data in the volumes is kept.
set -euo pipefail
TARGET="${1:?Usage: deploy/scripts/deploy.sh user@server}"
APP=/opt/inventrypro/app
ENV=/opt/inventrypro/.env.production

cd "$(dirname "$0")/../.."
echo "==> Copying the code to ${TARGET}:${APP}"
rsync -az --delete \
  --exclude '.git' --exclude 'node_modules' --exclude 'target' --exclude 'dist' --exclude 'storage' \
  --exclude '.env' --exclude '.env.*' --exclude '.claude' --exclude '.DS_Store' \
  ./ "${TARGET}:${APP}/"

echo "==> Building and starting (the first build takes 5–15 minutes)"
ssh "${TARGET}" "set -e; test -f ${ENV} || { echo 'Missing ${ENV}'; exit 1; }
  cd ${APP}
  docker compose -f deploy/production/compose.yaml --env-file ${ENV} up -d --build --remove-orphans
  docker image prune -f >/dev/null
  echo 'Waiting for the API...'
  for i in \$(seq 1 60); do
    if docker compose -f deploy/production/compose.yaml --env-file ${ENV} ps api | grep -q '(healthy)'; then echo 'API healthy'; break; fi
    sleep 5
  done
  docker compose -f deploy/production/compose.yaml --env-file ${ENV} ps"
echo "==> Done. Open https://\$(ssh ${TARGET} \"grep '^DOMAIN=' ${ENV} | cut -d= -f2\")"
