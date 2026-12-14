#!/usr/bin/env bash
# Makes a demo shop and prints its secret key once. Only a hash of it is stored.
# Start ./run.sh first: this needs the database and the built app.
set -euo pipefail
cd "$(dirname "$0")/.."

name=${1:?usage: scripts/create-shop.sh "Shop name"}
if [ ! -f .env ] || [ ! -f gateway/target/gateway.jar ]; then
  echo "Start ./run.sh first." >&2
  exit 1
fi
set -a
source .env
set +a

java -jar gateway/target/gateway.jar --paygate.create-shop="$name" \
  --spring.main.web-application-type=none --spring.main.banner-mode=off --logging.level.root=warn
