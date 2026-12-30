package dev.tradecore;

import static dev.tradecore.Book.*;
import static dev.tradecore.Book.Side.*;
import static dev.tradecore.Book.Status.*;
import static dev.tradecore.Book.Type.*;
import static org.assertj.core.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class BookTest {
  final Book book = new Book();

  Receipt place(String trader, Side side, int price, int qty) {
    return book.apply(
        book.sequence() + 1, trader, new Command(price == 0 ? MARKET : LIMIT, side, price, qty, 0));
  }

  Receipt cancel(String trader, long target) {
    return book.apply(book.sequence() + 1, trader, new Command(CANCEL, null, 0, 0, target));
  }

  Snapshot snap() {
    return book.snapshot("TEST");
  }

  @Test
  void bestPriceThenFifo() {
    place("a", SELL, 502, 5);
    place("b", SELL, 501, 4);
    place("c", SELL, 501, 3);
    Receipt r = place("d", BUY, 505, 8);
    assertThat(r.fills())
        .containsExactly(
            new Fill(4, 0, 2, BUY, 501, 4),
            new Fill(4, 1, 3, BUY, 501, 3),
            new Fill(4, 2, 1, BUY, 502, 1));
    assertThat(snap().asks()).containsExactly(new Depth(502, 4, 1));
    assertThat(book.position("d")).isEqualTo(new Position(8, -4009));
  }

  @Test
  void highestBidFirst() {
    place("low", BUY, 10, 1);
    place("high", BUY, 20, 5);
    var trade = place("seller", SELL, 11, 6);
    assertThat(trade.status()).isEqualTo(PARTIAL);
    assertThat(trade.fills().getFirst().price()).isEqualTo(20);
    assertThat(book.open("seller")).containsExactly(new Open(3, SELL, 11, 1));
    assertThat(snap().bids().getFirst().price()).isEqualTo(10);
  }

  @Test
  void marketRemainderNeverRests() {
    assertThat(place("buyer", BUY, 0, 10).status()).isEqualTo(EXPIRED);
    place("a", SELL, 100, 5);
    var r = place("buyer", BUY, 0, 8);
    assertThat(r.remaining()).isEqualTo(3);
    assertThat(r.status()).isEqualTo(EXPIRED);
    assertThat(snap().active()).isZero();
  }

  @Test
  void cancelOwnershipAndPartial() {
    place("a", BUY, 100, 40);
    place("b", BUY, 100, 60);
    place("c", SELL, 0, 15);
    assertThat(cancel("b", 1).status()).isEqualTo(NOT_OPEN);
    assertThat(cancel("a", 1)).isEqualTo(new Receipt(5, CANCELLED, 25, List.of()));
    assertThat(cancel("a", 1).status()).isEqualTo(NOT_OPEN);
    assertThat(snap().bids()).containsExactly(new Depth(100, 60, 1));
    assertThat(cancel("b", 2).status()).isEqualTo(CANCELLED);
    assertThat(snap().bids()).isEmpty();
  }

  @Test
  void selfTradeStopsAfterPriorFills() {
    place("x", SELL, 123, 5);
    place("y", SELL, 123, 2);
    var r = place("y", BUY, 130, 7);
    assertThat(r.status()).isEqualTo(SELF_TRADE_PREVENTED);
    assertThat(r.remaining()).isEqualTo(2);
    assertThat(book.position("y")).isEqualTo(new Position(5, -615));
    assertThat(snap().active()).isOne();
  }

  @Test
  void rejectsBadFieldsAndSequenceGaps() {
    assertThatThrownBy(() -> new Command(LIMIT, SELL, 0, 1, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Command(MARKET, BUY, 100, 1, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Command(CANCEL, BUY, 0, 0, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Command(LIMIT, SELL, 10, -1, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> book.apply(2, "x", new Command(MARKET, BUY, 0, 2, 0)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void largeValuesUseLong() {
    place("x", SELL, 100000000, 1000000);
    place("y", BUY, 0, 1000000);
    assertThat(book.position("x").cashDelta()).isEqualTo(100000000000000L);
  }

  @Test
  void randomizedConservationAndUncrossedBook() {
    Random gen = new Random(454);
    for (int i = 0; i < 10000; i++) {
      var r =
          place(
              "user" + gen.nextInt(15),
              gen.nextBoolean() ? BUY : SELL,
              gen.nextInt(30) + 100,
              gen.nextInt(100) + 1);
      Snapshot s = snap();
      if (!s.bids().isEmpty() && !s.asks().isEmpty())
        assertThat(s.bids().getFirst().price()).isLessThan(s.asks().getFirst().price());
      assertThat(r.remaining()).isNotNegative();
    }
    long shares = 0, cash = 0;
    for (int i = 0; i < 15; i++) {
      var p = book.position("user" + i);
      shares += p.shares();
      cash += p.cashDelta();
    }
    assertThat(cash).isZero();
    assertThat(shares).isZero();
  }
}
