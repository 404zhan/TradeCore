# TradeCore

A simulated exchange for six fictional stocks. Place limit and market orders, inspect live depth, cancel a resting order, and watch the book recover from its PostgreSQL journal.

[![Verify](https://github.com/404zhan/TradeCore/actions/workflows/verify.yml/badge.svg)](https://github.com/404zhan/TradeCore/actions/workflows/verify.yml)
[Run locally](#run-locally) · [API guide](docs/API.md) · [Architecture](docs/DESIGN.md) · [Benchmarks](BENCHMARKS.md)

![TradeCore terminal with a price chart, order book, trade tape and working limit order](docs/terminal.png)

## What the tests showed

| Workload | Local result |
|---|---|
| PostgreSQL-backed HTTP API | **3,799 orders/s** across 40,000 submissions and 16 concurrent clients, p99 **8.76 ms** |
| In-memory matching loop | **10.20 million submissions/s** on a repeating six-order JMH workload with 100,000 resting orders |
| WebSocket market feed | **500 concurrent clients** observed all 10 test trades each, p95 **146.5 ms** |
| Seeded replay | **1,000,000 orders + 108,596 cancels** produced identical receipt digests and final engine state |
| PostgreSQL restart | **42,023 journal commands** replayed with matching public snapshots |
| Differential test | **20,000 commands** agreed with an independent list-based reference matcher |

Each row is a separate test. The in-memory benchmark excludes transport, queuing, persistence and publication. See the [raw measurements and limitations](BENCHMARKS.md) before comparing results.

## Run locally

Use Docker Compose v2 and OpenSSL. From a fresh clone, generate a local password once. The .env file is ignored by Git.

```bash
git clone https://github.com/404zhan/TradeCore.git
cd TradeCore
(umask 077; set -C; printf 'PGPASSWORD=%s\n' "$(openssl rand -hex 24)" > .env)
docker compose up --build -d
docker compose logs -f app
```

Open [the terminal](http://localhost:8090) and select **Populate NOVA book** on a fresh market. This submits real simulator commands for two synthetic participants. The chart uses the latest 40 executions. The price change compares the first and last trade in that window.

1. Submit a **limit buy** below the best bid and watch it appear under **My orders**.
2. Cancel it, then send a small **market buy** to consume the best ask.
3. Inspect the tape and your net position. Open a private browser window for a second trader.

Visit [Swagger UI](http://localhost:8090/swagger-ui.html) for the HTTP contract. Stop with `docker compose down`. The named PostgreSQL volume persists.

To enable Kafka, use `STREAM_TRADES=true docker compose --profile events up --build -d`. Stop that stack with `docker compose --profile events down`. [Native Java setup and benchmark instructions](docs/RUN.md) are also available.

## How it works

```mermaid
flowchart LR
    UI[Trading terminal] --> API[Spring Boot REST]
    API --> Q[Bounded queue per symbol]
    Q --> B[Single-writer book]
    B --> DB[(PostgreSQL journal)]
    DB -->|replay on startup| B
    B -->|after commit| S[Public snapshots]
    S --> WS[WebSocket feed]
    WS --> UI
    DB --> O[Transactional outbox]
    O -. optional .-> K[Kafka]
```

| Component | Implementation |
|---|---|
| [Matching engine](src/main/java/dev/tradecore/Book.java) | Integer cents and whole shares, sorted price levels, FIFO priority, partial fills and self-trade prevention |
| [Exchange](src/main/java/dev/tradecore/Exchange.java) | One writer per symbol, retry keys, bounded queues and deterministic recovery |
| [Schema](src/main/resources/db/migration/V1__exchange.sql) | Flyway migration, append-only commands and executions, optional outbox |
| [Market feed](src/main/java/dev/tradecore/Feed.java) | Coalesced public snapshots with virtual-thread sends |
| [Publisher](src/main/java/dev/tradecore/Publisher.java) | Kafka fill receipts keyed by symbol, with at-least-once delivery |
| [Tests](src/test/java/dev/tradecore) | Matching rules, reference comparison, rollback, concurrent retries and real WebSocket requests |

## Scope

TradeCore is a single-process learning and benchmarking project. It uses fictional instruments and no external trading venue. Positions and cash changes are simulated. The sandbox permits negative balances and short inventory. Trader keys identify local sessions. It has no account recovery, pre-trade credit checks, regulatory controls or real settlement. Keep it on loopback. [Design boundaries and failure handling](docs/DESIGN.md)
