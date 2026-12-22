#!/usr/bin/env bash
# Connects the live API to Supabase Storage (uploaded files) and Brevo (email), then redeploys it.
#
#   bash deploy/scripts/connect-services.sh            # both
#   bash deploy/scripts/connect-services.sh storage    # Supabase Storage only
#   bash deploy/scripts/connect-services.sh email      # Brevo only
#
# Keys are typed at hidden prompts, checked with the service, and sent straight to Vercel as sensitive variables. They are
# not printed, saved on this computer, or put in the repository.
set -euo pipefail

SCOPE="${VERCEL_SCOPE:-imaginr}"
PROJECT="${VERCEL_API_PROJECT:-inventoryproone-api}"
SUPABASE_REF="${SUPABASE_REF:-vwdfqcogshzpwsjujmjb}"
REGION="${SUPABASE_REGION:-eu-west-1}"
BUCKET="${S3_BUCKET:-inventrypro-files}"
S3_URL="${S3_ENDPOINT:-https://$SUPABASE_REF.storage.supabase.co/storage/v1/s3}"
SMTP="${SMTP_HOST:-smtp-relay.brevo.com}"
SMTP_PORT="${SMTP_PORT:-2525}"   # 587 is blocked on many home and office networks, which would fail the check below

what="${1:-all}"
case "$what" in all|storage|email) ;; *) echo "Use: storage, email, or nothing for both."; exit 1 ;; esac
cd "$(dirname "$0")/../.."
command -v vercel >/dev/null || { echo "Install the Vercel CLI first: npm i -g vercel"; exit 1; }
vercel whoami >/dev/null 2>&1 || { echo "Sign in to Vercel first: vercel login"; exit 1; }

put() { # name value [--sensitive]
  local out
  if ! out="$(printf '%s' "$2" | vercel env add "$1" -e production --project "$PROJECT" --scope "$SCOPE" --force --yes ${3:-} 2>&1)"; then
    echo "Could not set $1:"; printf '%s\n' "$out"; exit 1
  fi
  echo "  set $1"
}
# A value inside a curl config file: keys go in through standard input, so they never show in the process list.
quoted() { local v="${1//\\/\\\\}"; printf '"%s"' "${v//\"/\\\"}"; }

if [ "$what" != email ]; then
  echo
  echo "SUPABASE STORAGE"
  echo "In Supabase open: Project Settings > Storage > S3 access keys > New access key"
  echo "  https://supabase.com/dashboard/project/$SUPABASE_REF/storage/s3"
  read -rp "Access key ID: " s3_id
  read -rsp "Secret access key (hidden): " s3_secret; echo
  [ -n "$s3_id" ] && [ -n "$s3_secret" ] || { echo "Both keys are needed."; exit 1; }
  s3() { # method path
    printf 'user = %s\n' "$(quoted "$s3_id:$s3_secret")" |
      curl -sS -m 30 -K - --aws-sigv4 "aws:amz:$REGION:s3" -X "$1" -o /dev/null -w '%{http_code}' "$S3_URL$2"
  }
  code="$(s3 GET "/$BUCKET?list-type=2&max-keys=1" || true)"
  if [ "$code" = 404 ]; then
    echo "Creating the private bucket $BUCKET..."
    s3 PUT "/$BUCKET" >/dev/null || true
    code="$(s3 GET "/$BUCKET?list-type=2&max-keys=1" || true)"
  fi
  if [ "$code" != 200 ]; then
    echo "Supabase Storage did not accept this (HTTP ${code:-none}). Nothing was changed."
    echo "Check both keys, and that S3 connection is enabled on that page. If the bucket is the problem, create a PRIVATE bucket named $BUCKET under Storage."
    exit 1
  fi
  echo "Supabase Storage works. Saving..."
  put S3_ENDPOINT "$S3_URL"
  put S3_REGION "$REGION"
  put S3_BUCKET "$BUCKET"
  put S3_PATH_STYLE true
  put S3_ACCESS_KEY "$s3_id" --sensitive
  put S3_SECRET_KEY "$s3_secret" --sensitive
  put STORAGE_PROVIDER s3
  unset s3_id s3_secret
fi

if [ "$what" != storage ]; then
  echo
  echo "BREVO EMAIL"
  echo "1. In Brevo open: Settings > SMTP & API > SMTP     https://app.brevo.com/settings/keys/smtp"
  echo "2. The sender address must be verified under Senders  https://app.brevo.com/senders/list"
  smtp_login="${SMTP_USERNAME:-}"; mail_from="${MAIL_FROM:-}"   # may be given beforehand; the key is always typed
  [ -n "$smtp_login" ] || read -rp "SMTP login (shown on that page): " smtp_login
  read -rsp "SMTP key (hidden; starts with xsmtpsib-): " smtp_key; echo
  [ -n "$mail_from" ] || read -rp "Verified sender address (emails come from it): " mail_from
  read -rp "Send a test email to (leave empty to skip): " mail_to
  [ -n "$smtp_login" ] && [ -n "$smtp_key" ] && [[ "$mail_from" == *@*.* ]] || { echo "The login, the key and a sender address are needed."; exit 1; }
  mail() { # further curl options; the message is read from file descriptor 3
    printf 'user = %s\n' "$(quoted "$smtp_login:$smtp_key")" | curl -sS -m 40 -K - --ssl-reqd --url "smtp://$SMTP:$SMTP_PORT" "$@"
  }
  if ! mail -X NOOP >/dev/null; then
    echo "Brevo did not accept this login and key. Nothing was changed for email."; exit 1
  fi
  if [ -n "$mail_to" ]; then
    message="$(mktemp)"; trap 'rm -f "$message"' EXIT
    printf 'From: InventryPro <%s>\r\nTo: <%s>\r\nSubject: InventryPro test email\r\n\r\nEmail from InventryPro is connected.\r\n' "$mail_from" "$mail_to" > "$message"
    mail --mail-from "$mail_from" --mail-rcpt "$mail_to" --upload-file "$message" || { echo "Brevo refused the test email. Is $mail_from verified as a sender? Nothing was changed for email."; exit 1; }
    echo "Test email handed to Brevo for $mail_to. Check the inbox and spam folder."
  fi
  echo "Brevo works. Saving..."
  put SMTP_HOST "$SMTP"
  put SMTP_PORT "$SMTP_PORT"
  put SMTP_AUTH true
  put SMTP_STARTTLS true
  put SMTP_USERNAME "$smtp_login"
  put SMTP_PASSWORD "$smtp_key" --sensitive
  put MAIL_FROM "$mail_from"
  put MAIL_ENABLED true
  unset smtp_key
fi

echo
echo "Redeploying the API with the new settings..."
exec bash deploy/scripts/vercel-api-setup.sh --deploy
