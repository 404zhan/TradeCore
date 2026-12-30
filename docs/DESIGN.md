# Design and failure handling

## Matching rules

Each instrument has two Java TreeMaps. Bids sort high to low, asks low to high. A price level stores its aggregate share count and a LinkedHashMap keyed by the original sequence. The first entry retains priority across partial fills. An order-ID index locates a resting order in expected constant time. Updating or removing a price level requires O(log P) tree work for P levels. An aggressive order can traverse multiple levels and generate multiple fills.

Each successful match trades at the resting order's price. A crossing limit order stops when the next price breaches its limit. Its unfilled quantity rests at the submitted price. Unfilled market quantity expires. If the next maker belongs to the incoming trader, the incoming remainder is discarded, prior fills stand and the maker remains in place. Cancels never remove another trader's order.

### Worked example

| Sequence | Command | Effect |
|---|---|---|
| 1 | A sells 5 at $101 | First ask at $101 |
| 2 | B sells 4 at $100 | Best ask improves to $100 |
| 3 | C sells 3 at $100 | Behind B in the queue |
| 4 | D buys 8 with a $105 limit | 4 from B, 3 from C, 1 from A |

A retains 4 shares at $101. D receives 8 shares with a cash delta of −$801. A separate [test](../src/test/java/dev/tradecore/BookTest.java) exercises this pattern using cent-denominated inputs.

## Concurrency and visibility

One executor thread owns each instrument. New commands and private account reads enter a bounded queue of 512 tasks. Queue admission establishes arrival order for that instrument. Concurrent HTTP requests have no global arrival ordering. Distinct symbols can execute concurrently. Saturation yields HTTP 429. Every command is identified by symbol, trader fingerprint and request UUID.

The writer checks the durable key, advances its local book and writes the command, receipt, fills and optional outbox row in one PostgreSQL transaction. A volatile immutable snapshot becomes visible only after commit. A lost response can be retried with the same key and body. On a database error the in-memory candidate is discarded. The next queued command or account read reconstructs the book before proceeding. Until recovery, public views can show the previous committed snapshot.

The database is authoritative. Startup streams each symbol's journal in order, checks sequence continuity and compares each recomputed receipt to the stored value. A mismatch fails startup. Replay assumes the same matching rules and serialization contract. There are no checkpoints, so startup time scales with journal length. Run only **one matching instance per database**. Horizontal replication needs explicit ownership and failover coordination.

## Delivery

The WebSocket feed publishes changed snapshots at roughly 100 ms intervals. Each client can have one send in flight. Slow clients can skip intermediate states and receive the latest snapshot on a subsequent tick. A snapshot includes 15 levels per side and the most recent 40 fills. The terminal displays the top six levels. Use REST for historical executions.

With STREAM_TRADES enabled, a transaction with executions queues one receipt. An asynchronous worker sends it to Kafka topic `tradecore.fills` with the symbol as key. A crash between broker acknowledgement and outbox deletion can cause duplicates. Deduplicate fills by symbol, sequence and fill index. Kafka outages can cause backlog and delay later publications. Enabling Kafka later does not backfill historical trades. The WebSocket path operates independently.

## Data and security assumptions

Each tab on the same origin shares a browser-generated UUID through local storage. The API derives a trader fingerprint from that key and stores only the fingerprint. Possession of the UUID grants access to its orders. Use separate browser profiles for distinct participants. Clearing local storage loses access to prior private orders. The API does not authenticate a person's identity.

A position is a signed share count plus the cash change from executions. There are no external deposits, mark-to-market P&L, risk limits, fees or clearing. The simulator does not enforce short-sale restrictions or credit checks. Long-lived deployments would need rate limits, bounded retention, durable snapshots, backpressure policies, identity controls and operational recovery testing.
