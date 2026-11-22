#!/usr/bin/env bash
set -Eeuo pipefail
psql --no-psqlrc --set=ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --file=/opt/taxido/provision-postgis.sql
