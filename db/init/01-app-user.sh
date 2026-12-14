#!/bin/sh
# Runs once, when the database is first created. The migrations grant rights to
# the role paygate_app; the app logs in as a member of it, never as the owner.
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v password="$APP_DB_PASSWORD" <<'SQL'
CREATE ROLE paygate_app NOLOGIN;
CREATE ROLE paygate_service LOGIN PASSWORD :'password' IN ROLE paygate_app;
SQL
