#!/usr/bin/env bash
# Restores a backup made by backup.sh. THIS REPLACES the current database and files.
#   deploy/scripts/restore.sh /opt/inventrypro/backups/db-20270101-0230.sql.gz /opt/inventrypro/backups/files-20270101-0230.tar.gz
set -euo pipefail
DB="${1:?Usage: restore.sh db-backup.sql.gz [files-backup.tar.gz]}"
FILES="${2:-}"
cd /opt/inventrypro/app
COMPOSE="docker compose -f deploy/production/compose.yaml --env-file /opt/inventrypro/.env.production"
read -r -p "This replaces the live database. Type RESTORE to continue: " ok
[ "$ok" = "RESTORE" ] || { echo "Cancelled."; exit 1; }
$COMPOSE stop api web
gunzip -c "$DB" | $COMPOSE exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" "$MYSQL_DATABASE"'
if [ -n "$FILES" ]; then
  docker run --rm -v inventrypro_api-storage:/files -v "$(dirname "$FILES")":/backup alpine sh -c "rm -rf /files/* && tar xzf /backup/$(basename "$FILES") -C /files"
fi
$COMPOSE start api web
echo "Restored. Check the app, then the next nightly backup continues as usual."
