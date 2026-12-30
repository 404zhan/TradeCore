# Trading API

The Compose host is `http://localhost:8090`. Native Java defaults to port 8080. Use [Swagger UI](http://localhost:8090/swagger-ui.html) or the [OpenAPI JSON](http://localhost:8090/v3/api-docs).

| Request | Response |
|---|---|
| GET /api/markets | Snapshots for NOVA, ORBT, LUMA, VOLT, AXIS and PEAK |
| GET /api/{symbol}/book | Current depth, sequence, volume and recent trades |
| GET /api/{symbol}/trades | Up to 100 fills, newest first. Pass before and beforeIndex for the exclusive sequence/index cursor |
| GET /api/{symbol}/account | Trader-Key required. Net position, open orders and 30 latest command receipts |
| POST /api/{symbol}/orders | Trader-Key and Idempotency-Key required. Submit a limit, market or cancel command |
| WS /feed | Public JSON array of market snapshots. Reconnect to obtain current state |

The two headers use UUIDs. Keep Trader-Key private. Reuse the idempotency key only when repeating the same command. A retry returns the original receipt, including its status at submission. Consult the account endpoint for remaining open orders. History shows command outcomes at submission, including subsequent cancels as separate records.

## Try a partial fill and cancel

This example uses Bash, curl, jq and uuidgen against a **fresh NOVA book**. Quantities are whole shares (1 to 1,000,000). Prices are USD cents (1 to 100,000,000 for limit orders). A resting order's sequence is its order ID within the instrument.

```bash
set -euo pipefail
base=http://127.0.0.1:8090/api/NOVA
alice=$(uuidgen)
bob=$(uuidgen)
submit() {
  curl -fsS "$base/orders" -H "Trader-Key: $1" -H "Idempotency-Key: $2" \
    -H 'Content-Type: application/json' -d "$3"
}
offer=$(submit "$alice" "$(uuidgen)" '{"type":"LIMIT","side":"SELL","price":10000,"quantity":7}')
target=$(jq -er .sequence <<< "$offer")
key=$(uuidgen)
for attempt in 1 2; do
  submit "$bob" "$key" '{"type":"MARKET","side":"BUY","quantity":5}' | jq .
done
curl -fsS "$base/account" -H "Trader-Key: $alice" | jq .
submit "$alice" "$(uuidgen)" "{\"type\":\"CANCEL\",\"target\":$target}" | jq .
curl -fsS "$base/trades" | jq .
```

Bob's second request should return the same receipt. Alice should have two resting shares before cancellation. One trade of five shares appears in history.

## Outcomes

- OPEN and PARTIAL indicate a resting remainder. FILLED means no shares remain.
- EXPIRED means unfilled market quantity was discarded. SELF_TRADE_PREVENTED means matching stopped at the trader's own order.
- CANCELLED reports the quantity removed. NOT_OPEN covers absent orders, already closed orders and another participant's orders.
- HTTP 400 indicates invalid data. HTTP 404 identifies an unknown symbol. HTTP 409 indicates an existing key with a different command. Retry HTTP 429 or 503 with bounded backoff and the same body and key.
