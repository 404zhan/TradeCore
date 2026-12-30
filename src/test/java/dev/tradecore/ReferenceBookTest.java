package dev.tradecore;

import static dev.tradecore.Book.*;
import static dev.tradecore.Book.Side.*;
import static dev.tradecore.Book.Status.*;
import static dev.tradecore.Book.Type.*;
import static org.assertj.core.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

/** Slow specification using a flat list, independent of the price-level implementation. */
class ReferenceBookTest {
  record Row(long id, String owner, Side side, int price, int quantity) {}

  final List<Row> rows = new ArrayList<>();

  Receipt reference(long seq, String trader, Command cmd) {
    if (cmd.type() == CANCEL) {
      for (Row r : rows)
        if (r.id == cmd.target() && r.owner.equals(trader)) {
          rows.remove(r);
          return new Receipt(seq, CANCELLED, r.quantity, List.of());
        }
      return new Receipt(seq, NOT_OPEN, 0, List.of());
    }
    int remaining = cmd.quantity();
    var executions = new ArrayList<Fill>();
    boolean buy = cmd.side() == BUY;
    Comparator<Row> price = Comparator.comparingInt(Row::price);
    if (!buy) price = price.reversed();
    var bestFirst = price.thenComparingLong(Row::id);
    while (remaining > 0) {
      var match =
          rows.stream()
              .filter(r -> r.side != cmd.side())
              .filter(
                  r ->
                      cmd.type() == MARKET
                          || (buy ? r.price <= cmd.price() : r.price >= cmd.price()))
              .min(bestFirst);
      if (match.isEmpty()) break;
      Row maker = match.get();
      if (trader.equals(maker.owner))
        return new Receipt(seq, SELF_TRADE_PREVENTED, remaining, executions);
      rows.remove(maker);
      int executed = Math.min(remaining, maker.quantity);
      remaining -= executed;
      executions.add(new Fill(seq, executions.size(), maker.id, cmd.side(), maker.price, executed));
      if (executed < maker.quantity)
        rows.add(
            new Row(maker.id, maker.owner, maker.side, maker.price, maker.quantity - executed));
    }
    if (remaining == 0) return new Receipt(seq, FILLED, 0, executions);
    if (cmd.type() == MARKET) return new Receipt(seq, EXPIRED, remaining, executions);
    rows.add(new Row(seq, trader, cmd.side(), cmd.price(), remaining));
    return new Receipt(seq, executions.isEmpty() ? OPEN : PARTIAL, remaining, executions);
  }

  @Test
  void compareTwentyThousandCommands() {
    Book book = new Book();
    Random rng = new Random(1207);
    for (long seq = 1; seq <= 20000; seq++) {
      String trader = "p" + rng.nextInt(20);
      Command cmd;
      if (!rows.isEmpty() && rng.nextInt(8) == 0) {
        Row r = rows.get(rng.nextInt(rows.size()));
        cmd = new Command(CANCEL, null, 0, 0, r.id);
        if (rng.nextBoolean()) trader = r.owner;
      } else {
        boolean market = rng.nextInt(6) == 0;
        cmd =
            new Command(
                market ? MARKET : LIMIT,
                rng.nextBoolean() ? BUY : SELL,
                market ? 0 : 100 + rng.nextInt(16),
                rng.nextInt(50) + 1,
                0);
      }
      assertThat(book.apply(seq, trader, cmd))
          .as("command %d", seq)
          .isEqualTo(reference(seq, trader, cmd));
    }
    for (int i = 0; i < 20; i++) {
      String trader = "p" + i;
      assertThat(book.open(trader))
          .containsExactlyElementsOf(
              rows.stream()
                  .filter(r -> r.owner.equals(trader))
                  .sorted(Comparator.comparingLong(Row::id))
                  .map(r -> new Open(r.id, r.side, r.price, r.quantity))
                  .toList());
    }
  }
}
