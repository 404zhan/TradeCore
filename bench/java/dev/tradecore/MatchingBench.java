package dev.tradecore;

import static dev.tradecore.Book.Side.*;
import static dev.tradecore.Book.Type.*;

import dev.tradecore.Book.Command;
import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@Threads(1)
@Fork(
    value = 2,
    jvmArgsAppend = {"-Xms512m", "-Xmx512m"})
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
public class MatchingBench {
  private Book book;
  private int step;
  private long seq;
  private static final Command[] FLOW = {
    new Command(LIMIT, SELL, 10002, 10, 0),
    new Command(LIMIT, SELL, 10002, 30, 0),
    new Command(MARKET, BUY, 0, 15, 0),
    new Command(LIMIT, BUY, 10003, 25, 0),
    new Command(LIMIT, BUY, 9999, 40, 0),
    new Command(MARKET, SELL, 0, 40, 0)
  };

  @Setup(Level.Iteration)
  public void seed() {
    book = new Book();
    step = 0;
    seq = 0;
    for (int i = 0; i < 100000; i++) {
      boolean bid = i % 2 == 0;
      book.apply(
          ++seq,
          "seed",
          new Command(LIMIT, bid ? BUY : SELL, bid ? 9900 - i % 1000 : 10100 + i % 1000, 50, 0));
    }
  }

  @Benchmark
  public Book.Receipt submit() {
    Command c = FLOW[step];
    if (++step == FLOW.length) step = 0;
    return book.apply(++seq, c.side() == BUY ? "buyer" : "seller", c);
  }
}
