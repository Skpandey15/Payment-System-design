#!/usr/bin/env bash
# Starts everything: PostgreSQL and Kafka in Docker, the simulator and the gateway
# on this machine. Ctrl+C stops the two apps; "docker-compose down" stops the rest.
set -euo pipefail
cd "$(dirname "$0")"

# Each copy gets its own random secrets, kept in .env and never in Git.
# If you delete .env, also delete the old database: docker-compose down -v
touch .env
chmod 600 .env
add_secret() {
  grep -q "^$1=" .env || printf '%s=%s\n' "$1" "$(openssl rand -hex 24)" >> .env
}
add_secret POSTGRES_PASSWORD
add_secret APP_DB_PASSWORD
set -a
source .env
set +a

docker-compose up -d --wait
./mvnw -q -B -ntp -DskipTests package

java -jar simulator/target/simulator.jar &
simulator=$!
trap 'kill "$simulator" 2>/dev/null || true' EXIT
java -jar gateway/target/gateway.jar
