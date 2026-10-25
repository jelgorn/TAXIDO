#!/usr/bin/env bash
set -Eeuo pipefail

: "${TAXIDO_DB_APP_PASSWORD:?Application password is required}"
: "${TAXIDO_DB_MIGRATION_PASSWORD:?Migration password is required}"

psql --no-psqlrc --set=ON_ERROR_STOP=1 \
    --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    --set=db_name="$POSTGRES_DB" \
    --file=/opt/taxido/bootstrap.sql
