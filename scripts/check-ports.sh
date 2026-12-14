#!/usr/bin/env bash
# Fails if anything of ours can be reached from outside this machine.
# Run it while ./run.sh is up. (Threat 4.2 in docs/05-THREATS.md.)
set -euo pipefail

failed=0
for port in "${POSTGRES_PORT:-15432}" "${KAFKA_PORT:-29092}" "${GATEWAY_PORT:-8180}" "${SIMULATOR_PORT:-8190}"; do
  addresses=$(lsof -nP -iTCP:"$port" -sTCP:LISTEN 2>/dev/null | awk 'NR>1 {print $9}' | sort -u || true)
  if [ -z "$addresses" ]; then
    echo "$port  NOT LISTENING"
    failed=1
    continue
  fi
  while read -r address; do
    case $address in
      127.0.0.1:* | '[::1]:'*) echo "$port  ok    $address" ;;
      *)
        echo "$port  OPEN TO THE NETWORK  $address"
        failed=1
        ;;
    esac
  done <<<"$addresses"
done
exit "$failed"
