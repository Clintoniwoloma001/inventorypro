#!/usr/bin/env bash
# Creates (the first time) and deploys the InventoryPro API to Vercel as a container, connected to Supabase.
#
#   bash deploy/scripts/vercel-api-setup.sh            # set missing settings, then deploy
#   bash deploy/scripts/vercel-api-setup.sh --deploy   # deploy only (after code changes)
#
# The web project (inventoryproone.vercel.app, Root Directory apps/web) forwards /api/* to this project; see
# apps/web/vercel.json. The script asks for the Supabase database password and the first platform administrator's
# password and sends them straight to Vercel as sensitive variables: they are not saved on this computer or printed.
# The JWT and encryption secrets are generated here once and never shown.
set -euo pipefail

SCOPE="${VERCEL_SCOPE:-imaginr}"
PROJECT="${VERCEL_API_PROJECT:-inventoryproone-api}"
WEB_URL="${APP_WEB_URL:-https://inventoryproone.vercel.app}"
SUPABASE_REF="${SUPABASE_REF:-vwdfqcogshzpwsjujmjb}"
POOLER_HOST="${SUPABASE_POOLER_HOST:-aws-0-eu-west-1.pooler.supabase.com}"
ADMIN_EMAIL="${PLATFORM_ADMIN_EMAIL:-admin@inventorypro.com}"

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

command -v vercel >/dev/null || { echo "Install the Vercel CLI first: npm i -g vercel"; exit 1; }
command -v openssl >/dev/null || { echo "openssl is needed to generate secrets."; exit 1; }
vercel whoami --scope "$SCOPE" >/dev/null 2>&1 || { echo "Sign in to Vercel first: vercel login"; exit 1; }

v() { vercel "$@" --scope "$SCOPE"; }

if [ "${1:-}" != "--deploy" ]; then
  # ---- 1. The project: a container built from Dockerfile.vercel at the repository root.
  if ! v project inspect "$PROJECT" >/dev/null 2>&1; then
    echo "Creating Vercel project $PROJECT..."
    v project create "$PROJECT" >/dev/null
  fi
  v project update "$PROJECT" --framework container >/dev/null || echo "Note: set the project's Framework Preset to Container in Vercel if the build is not a container build."

  # ---- 2. Environment variables (Production).
  existing="$(v env ls --project "$PROJECT" -e production 2>/dev/null || true)"
  has() { printf '%s\n' "$existing" | awk '{print $1}' | grep -qx "$1"; }
  put() { # name value [--sensitive]
    local out
    if ! out="$(printf '%s' "$2" | v env add "$1" -e production --project "$PROJECT" --force --yes ${3:-} 2>&1)"; then
      echo "Could not set $1:"; printf '%s\n' "$out"; exit 1
    fi
    echo "  set $1"
  }

  # Passwords first, so nothing has to be typed later on.
  db_password=""; admin_password=""
  if ! has DB_PASSWORD || [ "${ASK_DB_PASSWORD:-}" = 1 ]; then
    echo
    echo "Supabase database password (Supabase > Project Settings > Database). Typing is hidden."
    read -rsp "Database password: " db_password; echo
    [ -n "$db_password" ] || { echo "No password entered."; exit 1; }
  fi
  if ! has PLATFORM_ADMIN_PASSWORD || [ "${ASK_ADMIN_PASSWORD:-}" = 1 ]; then
    echo
    echo "Password for the platform administrator $ADMIN_EMAIL (at least 8 characters). Typing is hidden."
    read -rsp "Admin password: " admin_password; echo
    read -rsp "Again: " admin_again; echo
    [ "$admin_password" = "$admin_again" ] || { echo "The passwords differ."; exit 1; }
    [ "${#admin_password}" -ge 8 ] || { echo "Use at least 8 characters."; exit 1; }
    unset admin_again
  fi

  echo
  echo "Saving settings on $PROJECT. This takes about a minute; nothing to type..."
  if [ -n "$db_password" ]; then put DB_PASSWORD "$db_password" --sensitive; fi
  if [ -n "$admin_password" ]; then put PLATFORM_ADMIN_PASSWORD "$admin_password" --sensitive; fi
  unset db_password admin_password
  put SPRING_PROFILES_ACTIVE prod
  put PORT 8080
  put DB_HOST "$POOLER_HOST"
  put DB_PORT 5432
  put DB_NAME postgres
  put DB_USERNAME "postgres.$SUPABASE_REF"
  put DB_SSLMODE require
  put DB_SCHEMA inventrypro
  put DB_POOL_SIZE 5
  put DB_POOL_MIN_IDLE 1
  put APP_WEB_URL "$WEB_URL"
  put APP_API_URL "$WEB_URL"
  put APP_CORS_ORIGINS "$WEB_URL"
  has MAIL_ENABLED || put MAIL_ENABLED false   # connect-services.sh turns it on with Brevo
  put PUSH_CONTACT "mailto:$ADMIN_EMAIL"
  put PLATFORM_ADMIN_EMAIL "$ADMIN_EMAIL"
  put PLATFORM_ADMIN_MUST_CHANGE_PASSWORD false
  # Every request reaches the container through Vercel, which overwrites X-Forwarded-For, so the client address in it
  # can be trusted (sign-in rate limits are per client address).
  put SERVER_TOMCAT_REMOTEIP_INTERNALPROXIES '.*'
  # Generated once: changing them later signs everyone out (JWT) and makes saved gateway keys unreadable (encryption).
  has APP_JWT_SECRET || put APP_JWT_SECRET "$(openssl rand -base64 48 | tr -d '\n')" --sensitive
  has APP_ENCRYPTION_KEY || put APP_ENCRYPTION_KEY "$(openssl rand -base64 48 | tr -d '\n')" --sensitive
fi

# ---- 3. Deploy from this checkout (the build runs on Vercel).
echo
echo "Deploying the API to production (the first build takes a few minutes)..."
v deploy --prod --project "$PROJECT" --yes

# ---- 4. Wait for the API to answer at the address apps/web/vercel.json forwards to.
url="https://$PROJECT.vercel.app"
echo "Waiting for $url/actuator/health ..."
for _ in $(seq 1 40); do
  code="$(curl -s -o /dev/null -w '%{http_code}' "$url/actuator/health" || true)"
  [ "$code" = 200 ] && { echo "API is up: $url"; break; }
  sleep 5
done
if [ "${code:-}" != 200 ]; then
  echo "The API did not answer yet (HTTP ${code:-none}). Check the deployment logs: vercel logs --project $PROJECT --scope $SCOPE"
  echo "If the project's address is not $url, put the real one in apps/web/vercel.json (the /api rewrite) and redeploy the web project."
  exit 1
fi
echo "Done. Redeploy the web project (push to GitHub) so it picks up apps/web/vercel.json, then open $WEB_URL/admin/login."
