# Performance and correctness report

**30 December 2026** · Apple M1, 8 GB RAM · macOS arm64 · Temurin 21.0.3 · PostgreSQL 14.19 · [Reproduction steps](docs/RUN.md)

## Durable HTTP order submission

[Client source](bench/orders.py) · [HTTP results](bench/http.json)

| Metric | Observed |
|---|---:|
| Orders accepted / attempted | 40,000 / 40,000 |
| Executions | 20,000 |
| Elapsed time | 10.5304 s |
| Submission throughput | **3,798.53 orders/s** |
| Median latency | 4.036 ms |
| p95 / p99 | 6.283 / 8.763 ms |
| Slowest response | 49.278 ms |
| HTTP errors | 0 |

One 512 MB maximum-heap JVM, the local PostgreSQL server and Python 3.13 clients shared the machine. Sixteen workers used persistent HTTP/1.1 connections over loopback. Each sent 125 warm-up orders and 2,500 measured orders. Four instruments each received traffic from two buyers and two sellers. Each submission was a one-share limit at the same price. Unique request IDs and distinct trader keys exercised normal journal writes. The timer includes HTTP submission, receipt parsing and a status check. It excludes key generation. There were no retries or TLS. Kafka was disabled and no feed clients were attached during this phase. The order books ended empty with 21,000 executed shares including warm-up.

This short closed-loop workload slows its arrival rate when responses stall. The results describe this machine and input distribution. They do not establish sustained capacity, expected WAN latency or performance under overloaded queues.

## Isolated matching algorithm

[JMH workload](bench/java/dev/tradecore/MatchingBench.java) · [Throughput JSON](bench/throughput.json) · [Latency JSON](bench/latency.json)

| JMH metric | Result |
|---|---:|
| Single-thread throughput | **10,200,390 submissions/s** |
| Reported score error | ±379,325 submissions/s |
| Median / p99 sampled duration | 0.084 / 0.250 µs |
| p99.9 / p99.99 | 1.666 / 12.203 µs |
| Maximum sampled duration | 7,684.096 µs |

JMH 1.37 used two forks, one thread, three one-second warm-up iterations and five one-second measurement iterations per fork, with a fixed 512 MB heap. Throughput and sampled duration were measured separately. Each iteration preloaded 100,000 resting orders outside the timer. The six-command repeating pattern adds two asks, sweeps both with a partial market fill, completes the second via a crossing limit, adds a bid and fills it with a market sell. Six submissions produce four fills. Inputs are preconstructed. JMH consumes the returned receipt.

This deliberately predictable pattern stays near the top of a warm book. It includes book updates, positions and receipt creation. It excludes I/O, JSON, queueing, persistence, networking, snapshots and Kafka. A submission can rest without executing. The score must not be described as end-to-end throughput or trades per second. Individual nanosecond-scale samples are sensitive to clock resolution.

## WebSocket delivery

[Fan-out script](bench/fanout.mjs) · [Delivery measurements](bench/websocket.json)

A Node 22.21.1 process opened **500 simultaneous sockets** and verified an initial snapshot from each one. Ten sequential rounds each supplied a resting ask, waited for the offer to propagate, then crossed it using a different trader. Every connection observed the target trade sequence in every round. The harness validated **5,000 of 5,000 expected observations** with no socket errors.

Median 95.525 ms · p95 146.486 ms · p99 162.974 ms · maximum 165.909 ms.

Measured from immediately before sending the buy request until the corresponding market snapshot was decoded by each client. The figures include matching, database commit, up to a feed scheduling interval plus any delays, serialization, delivery and the shared Node event loop. The next round waited for all observations. A burst can coalesce updates, so these results apply to spaced trades.

## Replay and verification

| Check | Evidence | Result |
|---|---|---|
| Synthetic file replay | [Program](bench/java/dev/tradecore/Replay.java) · [output](bench/replay.json) | 1,000,000 submissions, 108,596 cancels, 800,205 fills |
| PostgreSQL recovery | [Script](bench/restart.py) · [output](bench/restart.json) | 42,023 commands across six instruments, two resting orders after restart |
| Reference comparison | [JUnit test](src/test/java/dev/tradecore/ReferenceBookTest.java) | All 20,000 randomized command receipts and final open orders agreed |
| HTTP retry race | [Integration test](src/test/java/dev/tradecore/ExchangeTest.java) | 40 concurrent same-key attempts advanced one sequence |
| Java line coverage | [JaCoCo CSV](bench/coverage.csv) | 257 of 307 lines, 83.7% |

The synthetic generator used seed 89347, 128 traders, uniformly selected sides, 10% market-order probability, 201 potential limit prices, quantities from 1 to 100 and random cancellations of eligible resting orders. It serialized commands to a temporary binary file and replayed them through a fresh book. Both receipt-stream SHA-256 digests and the complete ordered resting state, positions, volume, sequence and tape agreed. The replay and digest took 801 ms in one run. This is a consistency check of the same algorithm in two books. The independent flat-list reference test provides a separate check of matching semantics.

For the database check, the HTTP run contributed 42,000 commands, the feed run added 20 and the restart script added three to exercise partial fills and resting orders. A fresh JVM read PostgreSQL and checked every recomputed receipt against the stored receipt. The public snapshot digests matched across the restart. This was a controlled process restart with intact storage. The million-order synthetic file test did not use PostgreSQL.

The local verification suite passed 15 tests. [GitHub Actions](https://github.com/404zhan/TradeCore/actions/workflows/verify.yml) runs Maven against PostgreSQL and separately starts a Compose stack, reads a real Kafka message, restarts the app and checks the recovered book. The Kafka smoke test does not measure broker throughput.
