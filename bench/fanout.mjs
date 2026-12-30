// Node 22+. Run after orders.py, on the same dedicated database.
import { writeFileSync } from "node:fs";
import { setTimeout as sleep } from "node:timers/promises";
import assert from "node:assert/strict";
const host = "127.0.0.1:" + (process.env.PORT || 8080),
  count = 500;
const sockets = [],
  seen = new Map(),
  samples = [];
let start = 0,
  target = -1,
  errors = 0;
async function until(condition) {
  for (let i = 0; i < 600; i++) {
    if (condition()) return;
    await sleep(25);
  }
  throw new Error(
    "Timeout. Received " + seen.size + " clients, " + errors + " errors",
  );
}
async function order(side) {
  const response = await fetch("http://" + host + "/api/PEAK/orders", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "Trader-Key": crypto.randomUUID(),
      "Idempotency-Key": crypto.randomUUID(),
    },
    body: JSON.stringify({ type: "LIMIT", side, quantity: 1, price: 12345 }),
  });
  assert(response.ok);
  return response.json();
}
try {
  for (let i = 0; i < count; i++) {
    const ws = new WebSocket("ws://" + host + "/feed");
    sockets.push(ws);
    ws.onerror = () => errors++;
    ws.onmessage = (e) => {
      const market = JSON.parse(e.data).find((x) => x.symbol === "PEAK");
      if (market.sequence === target && !seen.has(i)) {
        assert.equal(market.trades[0].sequence, target);
        samples.push(performance.now() - start);
      }
      if (target === -1 || market.sequence === target)
        seen.set(i, market.sequence);
    };
    if ((i + 1) % 25 === 0) await until(() => seen.size === i + 1);
  }
  for (let i = 0; i < 10; i++) {
    const offer = await order("SELL");
    assert.equal(offer.status, "OPEN");
    await sleep(250 + i * 7);
    seen.clear();
    target = offer.sequence + 1;
    start = performance.now();
    const buy = await order("BUY");
    assert.equal(buy.status, "FILLED");
    await until(() => seen.size === count);
  }
  samples.sort((a, b) => a - b);
  assert.equal(samples.length, 5000);
  assert.equal(errors, 0);
  assert(sockets.every((s) => s.readyState === 1));
  const stats = {
    clients: count,
    rounds: 10,
    observed: samples.length,
    errors,
  };
  for (const p of [50, 95, 99, 100])
    stats["p" + p + "ms"] =
      +samples[Math.ceil((p * samples.length) / 100) - 1].toFixed(3);
  console.log(stats);
  writeFileSync("bench/websocket.json", JSON.stringify(stats, null, 2));
} finally {
  sockets.forEach((ws) => ws.close());
}
