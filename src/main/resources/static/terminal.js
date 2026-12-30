const $ = (id) => document.getElementById(id),
  uid = () => crypto.randomUUID();
const key = localStorage.getItem("tc.trader") || uid();
localStorage.setItem("tc.trader", key);
const names = {
  NOVA: "Nova Dynamics",
  ORBT: "Orbit Networks",
  LUMA: "Luma Optics",
  VOLT: "Volt Electric",
  AXIS: "Axis Robotics",
  PEAK: "Peak Materials",
};
const fmt = (n) => n.toLocaleString("en-US"),
  price = (n) => (n == null ? "—" : (n / 100).toFixed(2)),
  usd = (n) =>
    n == null
      ? "—"
      : (n / 100).toLocaleString("en-US", {
          style: "currency",
          currency: "USD",
        });
let symbol = "NOVA",
  side = "BUY",
  markets = [],
  account,
  historyTab = false,
  changing = false,
  toastTimer,
  accountVersion = 0;
function toast(msg) {
  clearTimeout(toastTimer);
  $("notice").textContent = msg;
  $("notice").hidden = false;
  toastTimer = setTimeout(() => ($("notice").hidden = true), 4500);
}
async function request(url, options = {}) {
  const r = await fetch("/api/" + url, options);
  const data = await r.json();
  if (!r.ok)
    throw Object.assign(
      new Error(
        data.detail ||
          data.message ||
          "Request failed. Check order and connection.",
      ),
      { status: r.status },
    );
  return data;
}
function post(s, who, body, id = uid()) {
  return request(s + "/orders", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "Idempotency-Key": id,
      "Trader-Key": who,
    },
    body: JSON.stringify(body),
  });
}
const current = () => markets.find((m) => m.symbol === symbol);
async function refresh() {
  const v = ++accountVersion;
  const data = await request(symbol + "/account", {
    headers: { "Trader-Key": key },
  });
  if (v !== accountVersion) return;
  account = data;
  drawAccount();
}
function drawAccount() {
  if (!account) return;
  $("shares").textContent = fmt(account.position.shares);
  $("cash").textContent = usd(account.position.cashDelta);
  const node = $("orders");
  node.replaceChildren();
  const rows = historyTab ? account.recent : account.open.toReversed();
  if (!rows.length) {
    node.innerHTML =
      "<p>" +
      (historyTab
        ? "No submitted orders yet."
        : "No resting orders. Submit a limit order to join the book.") +
      "</p>";
    return;
  }
  for (const r of rows) {
    const div = document.createElement("div");
    div.className = "row order";
    if (historyTab) {
      div.textContent =
        "#" +
        r.sequence +
        " · " +
        r.status.replaceAll("_", " ") +
        " · " +
        r.fills.reduce((a, f) => a + f.quantity, 0) +
        " executed at submission";
    } else {
      div.innerHTML =
        "<span>#" +
        r.id +
        '</span><span class="' +
        (r.side === "BUY" ? "green" : "red") +
        '">' +
        r.side +
        "</span><span>" +
        fmt(r.remaining) +
        " @ " +
        usd(r.price) +
        "</span>";
      const cancel = document.createElement("button");
      cancel.textContent = "Cancel";
      cancel.onclick = () => send({ type: "CANCEL", target: r.id });
      div.append(cancel);
    }
    node.append(div);
  }
}
function graph(m) {
  const tape = m.trades.toReversed();
  if (!m.sequence || !tape.length) {
    $("graph").innerHTML = m.sequence
      ? "<p>Waiting for the first execution.</p>"
      : '<div><h2>Start a simulated market</h2><p>Place sample orders for two fictional traders and watch the trades appear here.</p><button id="demo">Populate ' +
        symbol +
        " book →</button></div>";
    if ($("demo")) $("demo").onclick = seed;
    return;
  }
  const prices = tape.map((x) => x.price),
    bottom = Math.min(...prices) - 5,
    top = Math.max(...prices) + 5;
  const maxSize = Math.max(...tape.map((t) => t.quantity));
  const w = Math.max(270, $("graph").clientWidth),
    right = w - 62;
  const x = (i) => 6 + ((right - 10) * i) / Math.max(1, tape.length - 1),
    y = (p) => 12 + (152 * (top - p)) / (top - bottom);
  const pts = tape.map((t, i) => x(i) + "," + y(t.price));
  const up = prices.at(-1) >= prices[0],
    color = up ? "#57dfb0" : "#ff7e88";
  const svg = [
    '<svg role="img" aria-label="Recent trade prices and share sizes" viewBox="0 0 ' +
      w +
      ' 255"><defs><linearGradient id="shade" x1="0" y1="0" x2="0" y2="1"><stop stop-color="' +
      color +
      '" stop-opacity=".25"/><stop offset="1" stop-color="' +
      color +
      '" stop-opacity="0"/></linearGradient></defs>',
  ];
  for (let i = 0; i < 5; i++) {
    const p = top - (i * (top - bottom)) / 4;
    svg.push(
      '<path d="M0 ' +
        y(p) +
        " H" +
        right +
        '" stroke="#30373e" stroke-dasharray="3 4"/><text x="' +
        (w - 1) +
        '" y="' +
        (y(p) + 4) +
        '" text-anchor="end">' +
        price(p) +
        "</text>",
    );
  }
  svg.push(
    '<polygon points="' +
      pts.join(" ") +
      " " +
      x(tape.length - 1) +
      ',168 6,168" fill="url(#shade)"/><polyline points="' +
      pts.join(" ") +
      '" fill="none" stroke="' +
      color +
      '" stroke-width="2.2" stroke-linejoin="round"/>',
  );
  tape.forEach((t, i) => {
    const h = 6 + (35 * t.quantity) / maxSize,
      barColor = t.aggressor === "BUY" ? "#57dfb0" : "#ff7e88";
    svg.push(
      '<rect x="' +
        (x(i) - 3) +
        '" y="' +
        (220 - h) +
        '" width="6" height="' +
        h +
        '" fill="' +
        barColor +
        '" opacity=".52"/><circle cx="' +
        x(i) +
        '" cy="' +
        y(t.price) +
        '" r="' +
        (i === tape.length - 1 ? 4 : 2.2) +
        '" fill="' +
        color +
        '"><title>#' +
        t.sequence +
        " · " +
        t.quantity +
        " @ " +
        usd(t.price) +
        "</title></circle>",
    );
  });
  svg.push(
    '<text x="0" y="246">LAST ' +
      prices.length +
      ' TRADES</text><text text-anchor="end" x="' +
      right +
      '" y="246">VOLUME · SHARES</text></svg>',
  );
  $("graph").innerHTML = svg.join("");
}
function draw() {
  const m = current();
  if (!m) return;
  $("markets").replaceChildren(
    ...markets.map((m) => {
      const b = document.createElement("button");
      b.className = m.symbol === symbol ? "current" : "";
      b.innerHTML = m.symbol + "<span>" + usd(m.trades[0]?.price) + "</span>";
      b.disabled = changing;
      b.onclick = () => {
        symbol = m.symbol;
        account = null;
        $("orders").replaceChildren();
        $("price").value = "";
        draw();
        refresh().catch((e) => toast(e.message));
      };
      return b;
    }),
  );
  $("ticker").textContent = symbol;
  $("name").textContent = names[symbol];
  const last = m.trades[0]?.price,
    first = m.trades.at(-1)?.price;
  $("last").textContent = usd(last);
  $("change").textContent = last
    ? (last >= first ? "+" : "") +
      ((last / first - 1) * 100).toFixed(2) +
      "% · window"
    : "";
  $("change").className = last >= first ? "green" : "red";
  $("seq").textContent = "SEQ " + fmt(m.sequence);
  $("volume").textContent = fmt(m.volume);
  $("count").textContent = fmt(m.active);
  let a = m.asks[0]?.price,
    b = m.bids[0]?.price;
  $("bid").textContent = usd(b);
  $("ask").textContent = usd(a);
  $("spread").textContent = "Spread  " + (a && b ? usd(a - b) : "—");
  if (!$("price").value && document.activeElement !== $("price") && (a || b))
    $("price").value = price(a || b);
  for (const [id, levels, col] of [
    ["asks", m.asks, "red"],
    ["bids", m.bids, "green"],
  ]) {
    const total = levels.slice(0, 6).reduce((sum, v) => sum + v.quantity, 0);
    let sum = 0;
    const rows = levels.slice(0, 6).map((v) => {
      sum += v.quantity;
      const row = document.createElement("button");
      row.className = "line";
      row.style.background =
        "linear-gradient(to left," +
        (col === "green" ? "#1a382f" : "#39232c") +
        " " +
        (100 * sum) / total +
        "%, transparent 0)";
      row.innerHTML =
        '<span class="' +
        col +
        '">' +
        price(v.price) +
        "</span><span>" +
        fmt(v.quantity) +
        "</span><span>" +
        fmt(sum) +
        "</span>";
      row.onclick = () => {
        $("type").value = "LIMIT";
        $("price").value = price(v.price);
        estimate();
      };
      return row;
    });
    $(id).replaceChildren(...(id === "asks" ? rows.reverse() : rows));
  }
  $("tape").innerHTML = m.trades
    .slice(0, 6)
    .map(
      (t) =>
        '<div class="line"><span class="' +
        (t.aggressor === "BUY" ? "green" : "red") +
        '">' +
        price(t.price) +
        "</span><span>" +
        fmt(t.quantity) +
        "</span><span>" +
        t.sequence +
        "</span></div>",
    )
    .join("");
  graph(m);
  estimate();
}
function estimate() {
  let market = $("type").value === "MARKET";
  $("priceLabel").hidden = $("price").disabled = market;
  $("estimate").textContent = market
    ? "At market"
    : usd(Math.round(100 * Number($("price").value)) * Number($("qty").value));
  $("place").textContent = (side === "BUY" ? "Buy " : "Sell ") + symbol;
  $("place").className = side === "SELL" ? "sell" : "";
  $("place").disabled = changing;
}
async function seed() {
  if (changing) return;
  changing = true;
  const s = symbol;
  const maker = uid(),
    taker = uid();
  const ticks = [
    -46, -40, -43, -34, -30, -37, -35, -29, -32, -20, -18, -28, -25, -26, -17,
    -12, -18, -9, -5, -11, -15, -8, -6, 3, 7, 4, -3, -7, 0, 7, 9, 6, 14, 11, 7,
    3, 8, 16, 13, 20,
  ];
  const base = 12345 + Object.keys(names).indexOf(s) * 2700;
  try {
    $("demo").disabled = true;
    const limit = (side, price, quantity) =>
      post(s, maker, { type: "LIMIT", side, price, quantity });
    for (let i = 0; i < ticks.length; i++) {
      let quantity = ((i * 37) % 130) + 10,
        up = i === 0 || ticks[i] >= ticks[i - 1];
      await limit(up ? "SELL" : "BUY", base + ticks[i], quantity);
      await post(s, taker, {
        type: "MARKET",
        side: up ? "BUY" : "SELL",
        quantity,
      });
    }
    for (let i = 0; i < 8; i++) {
      await limit("BUY", base + 19 - 2 * i, 35 + ((i * 67) % 177));
      await limit("SELL", base + 21 + 2 * i, 95 + ((i * 39) % 180));
    }
    toast("Sample trades recorded for " + s);
  } catch (e) {
    toast(e.message);
  } finally {
    changing = false;
    await reload();
  }
}
async function reload() {
  const data = await request("markets");
  receive(data);
  await refresh();
}
function receive(data) {
  const old = current()?.sequence;
  markets = data.map((m) => {
    let prev = markets.find((n) => n.symbol === m.symbol);
    return prev?.sequence > m.sequence ? prev : m;
  });
  draw();
  if (old !== current()?.sequence && !changing)
    refresh().catch((e) => toast(e.message));
}
async function send(body) {
  if (changing) return;
  changing = true;
  estimate();
  const s = symbol;
  const fingerprint = JSON.stringify([s, body]),
    pending = JSON.parse(sessionStorage.getItem("pending") || "null");
  const id = pending?.fingerprint === fingerprint ? pending.id : uid();
  sessionStorage.setItem("pending", JSON.stringify({ id, fingerprint }));
  try {
    const r = await post(s, key, body, id);
    sessionStorage.removeItem("pending");
    toast(
      s +
        " #" +
        r.sequence +
        " · " +
        r.status.replaceAll("_", " ") +
        " · " +
        r.fills.length +
        " fills",
    );
  } catch (e) {
    toast(
      e.status && e.status < 500
        ? e.message
        : "Result unknown. Retry the same order to reuse its key.",
    );
  } finally {
    changing = false;
    estimate();
    await reload().catch((e) => toast(e.message));
  }
}
$("ticket").onsubmit = (e) => {
  e.preventDefault();
  const type = $("type").value;
  send({
    type,
    side,
    price: type === "MARKET" ? 0 : Math.round(Number($("price").value) * 100),
    quantity: Number($("qty").value),
  });
};
for (const id of ["type", "price", "qty"]) $(id).oninput = estimate;
for (const id of ["buy", "sell"])
  $(id).onclick = () => {
    side = id.toUpperCase();
    $("buy").classList.toggle("active", id === "buy");
    $("sell").classList.toggle("active", id === "sell");
    estimate();
  };
for (const id of ["open", "history"])
  $(id).onclick = () => {
    historyTab = id === "history";
    $("history").classList.toggle("on", historyTab);
    $("open").classList.toggle("on", !historyTab);
    drawAccount();
  };
function connect() {
  const ws = new WebSocket(
    (location.protocol === "https:" ? "wss:" : "ws:") +
      "//" +
      location.host +
      "/feed",
  );
  ws.onmessage = (e) => {
    $("live").textContent = "Live";
    $("live").className = "ok";
    receive(JSON.parse(e.data));
  };
  ws.onclose = () => {
    $("live").textContent = "Reconnecting";
    $("live").className = "";
    setTimeout(connect, 1800);
  };
}
window.onresize = () => {
  if (current()) graph(current());
};
reload().catch((e) => toast(e.message));
connect();
