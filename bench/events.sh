#!/usr/bin/env bash
# Smoke-test a new Compose stack with the events profile.
set -euo pipefail
host=http://127.0.0.1:8090
curl -fsS --retry 45 --retry-delay 2 --retry-all-errors "$host/actuator/health"
order() {
  curl -fsS "$host/api/NOVA/orders" -H "Trader-Key: $(uuidgen)" -H "Idempotency-Key: $(uuidgen)" \
    -H 'Content-Type: application/json' -d "$1"
}
order '{"type":"LIMIT","side":"SELL","price":10000,"quantity":7}' | jq -e '.status=="OPEN"'
order '{"type":"MARKET","side":"BUY","quantity":5}' | jq -e '.status=="FILLED"'
docker compose exec -T broker /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server broker:9092 \
  --topic tradecore.fills --from-beginning --max-messages 1 --timeout-ms 60000 | jq -e '.fills[0].quantity==5 and .fills[0].price==10000'
docker compose restart app
sleep 3
curl -fsS --retry 30 --retry-delay 2 --retry-all-errors "$host/api/NOVA/book" | jq -e '.asks[0].quantity==2 and .volume==5'
