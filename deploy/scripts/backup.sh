#!/usr/bin/env bash
# Backs up the database and uploaded files (letterheads) to /opt/inventrypro/backups; keeps 14 days.
# Run by cron every night (see server-setup.sh), or by hand. Copy the backups off the server regularly too.
set -euo pipefail
DIR=/opt/inventrypro/backups
STAMP=$(date -u +%Y%m%d-%H%M)
cd /opt/inventrypro/app
COMPOSE="docker compose -f deploy/production/compose.yaml --env-file /opt/inventrypro/.env.production"

$COMPOSE exec -T mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers --events --set-gtid-purged=OFF "$MYSQL_DATABASE"' \
  | gzip -9 > "$DIR/db-$STAMP.sql.gz"
docker run --rm -v inventrypro_api-storage:/files:ro -v "$DIR":/backup alpine tar czf "/backup/files-$STAMP.tar.gz" -C /files .
find "$DIR" -name 'db-*.sql.gz' -mtime +14 -delete
find "$DIR" -name 'files-*.tar.gz' -mtime +14 -delete
echo "$(date -u) backup $STAMP done: $(du -h "$DIR/db-$STAMP.sql.gz" | cut -f1) database, $(du -h "$DIR/files-$STAMP.tar.gz" | cut -f1) files"
