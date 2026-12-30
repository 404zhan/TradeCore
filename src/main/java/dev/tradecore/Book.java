package dev.tradecore;

import static dev.tradecore.Book.Side.*;
import static dev.tradecore.Book.Type.*;

import java.util.*;

/** One thread owns a book. The exchange assigns a strictly increasing sequence per symbol. */
public final class Book {
  public enum Side {
    BUY,
    SELL
  }

  public enum Type {
    LIMIT,
    MARKET,
    CANCEL
  }

  public enum Status {
    OPEN,
    PARTIAL,
    FILLED,
    EXPIRED,
    SELF_TRADE_PREVENTED,
    CANCELLED,
    NOT_OPEN
  }

  public record Command(Type type, Side side, int price, int quantity, long target) {
    public Command {
      if (type == null) throw new IllegalArgumentException("Supply order type");
      if (type == CANCEL) {
        if (target <= 0 || quantity != 0 || price != 0 || side != null)
          throw new IllegalArgumentException("Cancellation needs only a target");
      } else if (target != 0
          || side == null
          || quantity < 1
          || quantity > 1000000
          || (type == LIMIT ? price < 1 || price > 100000000 : price != 0))
        throw new IllegalArgumentException("Check side, whole shares and limit price in cents");
    }
  }

  public record Fill(
      long sequence, int index, long maker, Side aggressor, int price, int quantity) {}

  public record Receipt(long sequence, Status status, int remaining, List<Fill> fills) {}

  public record Depth(int price, long quantity, int orders) {}

  public record Open(long id, Side side, int price, int remaining) {}

  public record Position(long shares, long cashDelta) {}

  public record Snapshot(
      String symbol,
      long sequence,
      List<Depth> bids,
      List<Depth> asks,
      List<Fill> trades,
      long volume,
      int active) {}

  private static final class Order {
    final long id;
    final String trader;
    final Side side;
    final int price;
    int left;

    Order(long id, String trader, Side side, int price, int left) {
      this.id = id;
      this.trader = trader;
      this.side = side;
      this.price = price;
      this.left = left;
    }

    Open view() {
      return new Open(id, side, price, left);
    }
  }

  private static final class Level {
    final LinkedHashMap<Long, Order> fifo = new LinkedHashMap<>();
    long shares;
  }

  private final NavigableMap<Integer, Level> bids = new TreeMap<>(Comparator.reverseOrder());
  private final NavigableMap<Integer, Level> asks = new TreeMap<>();
  private final Map<Long, Order> byId = new HashMap<>();
  private final Map<String, LinkedHashMap<Long, Order>> byOwner = new HashMap<>();
  private final Map<String, Position> positions = new TreeMap<>();
  private final ArrayDeque<Fill> tape = new ArrayDeque<>();
  private long sequence, volume;

  long sequence() {
    return sequence;
  }

  private NavigableMap<Integer, Level> levels(Side s) {
    return s == BUY ? bids : asks;
  }

  private void rest(Order o) {
    Level level = levels(o.side).computeIfAbsent(o.price, k -> new Level());
    level.fifo.put(o.id, o);
    level.shares += o.left;
    byId.put(o.id, o);
    byOwner.computeIfAbsent(o.trader, k -> new LinkedHashMap<>()).put(o.id, o);
  }

  private void remove(Order o, Level level) {
    level.shares -= o.left;
    level.fifo.remove(o.id);
    if (level.fifo.isEmpty()) levels(o.side).remove(o.price);
    byId.remove(o.id);
    var orders = byOwner.get(o.trader);
    orders.remove(o.id);
    if (orders.isEmpty()) byOwner.remove(o.trader);
  }

  private void credit(String owner, long shares, int price) {
    var p = position(owner);
    positions.put(
        owner,
        new Position(
            Math.addExact(p.shares, shares), Math.subtractExact(p.cashDelta, shares * price)));
  }

  public Receipt apply(long seq, String owner, Command c) {
    if (seq != sequence + 1) throw new IllegalStateException("Sequence gap");
    Objects.requireNonNull(owner);
    sequence = seq;
    if (c.type == CANCEL) {
      Order o = byId.get(c.target);
      if (o == null || !o.trader.equals(owner))
        return new Receipt(seq, Status.NOT_OPEN, 0, List.of());
      remove(o, levels(o.side).get(o.price));
      return new Receipt(seq, Status.CANCELLED, o.left, List.of());
    }
    int left = c.quantity;
    var opposite = c.side == BUY ? asks : bids;
    List<Fill> fills = new ArrayList<>();
    while (left > 0 && !opposite.isEmpty()) {
      var best = opposite.firstEntry();
      int price = best.getKey();
      if (c.type == LIMIT && (c.side == BUY ? c.price < price : c.price > price)) break;
      Level level = best.getValue();
      Order maker = level.fifo.firstEntry().getValue();
      if (maker.trader.equals(owner))
        return new Receipt(seq, Status.SELF_TRADE_PREVENTED, left, List.copyOf(fills));
      int size = Math.min(left, maker.left);
      left -= size;
      maker.left -= size;
      level.shares -= size;
      if (maker.left == 0) remove(maker, level);
      int signed = c.side == BUY ? size : -size;
      credit(owner, signed, price);
      credit(maker.trader, -signed, price);
      var fill = new Fill(seq, fills.size(), maker.id, c.side, price, size);
      fills.add(fill);
      tape.addFirst(fill);
      if (tape.size() > 40) tape.removeLast();
      volume = Math.addExact(volume, size);
    }
    Status status;
    if (left == 0) status = Status.FILLED;
    else if (c.type == MARKET) status = Status.EXPIRED;
    else {
      rest(new Order(seq, owner, c.side, c.price, left));
      status = fills.isEmpty() ? Status.OPEN : Status.PARTIAL;
    }
    return new Receipt(seq, status, left, List.copyOf(fills));
  }

  Position position(String owner) {
    return positions.getOrDefault(owner, new Position(0, 0));
  }

  List<Open> open(String owner) {
    var orders = byOwner.get(owner);
    return orders == null ? List.of() : orders.values().stream().map(Order::view).toList();
  }

  private List<Depth> depth(NavigableMap<Integer, Level> levels) {
    return levels.entrySet().stream()
        .limit(15)
        .map(e -> new Depth(e.getKey(), e.getValue().shares, e.getValue().fifo.size()))
        .toList();
  }

  Snapshot snapshot(String symbol) {
    return new Snapshot(
        symbol, sequence, depth(bids), depth(asks), List.copyOf(tape), volume, byId.size());
  }

  // Full state for replay checks. Includes every resting order, not just displayed depth.
  List<String> state() {
    var rows = new ArrayList<String>();
    rows.add(sequence + " " + volume);
    for (var side : List.of(bids, asks))
      for (var level : side.values())
        for (var order : level.fifo.values()) rows.add(order.trader + " " + order.view());
    positions.forEach((k, v) -> rows.add(k + " " + v));
    tape.forEach(f -> rows.add(f.toString()));
    return rows;
  }
}
