package dev.tradecore;

import static dev.tradecore.Book.*;
import static org.springframework.http.HttpStatus.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class Exchange {
  static final List<String> SYMBOLS = List.of("NOVA", "ORBT", "LUMA", "VOLT", "AXIS", "PEAK");

  record Account(Position position, List<Open> open, List<Receipt> recent) {}

  private final Map<String, Lane> lanes = new LinkedHashMap<>();
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final ObjectMapper json;
  private final boolean stream;

  Exchange(
      JdbcTemplate db,
      TransactionTemplate tx,
      ObjectMapper json,
      @Value("${STREAM_TRADES:false}") boolean stream) {
    this.db = db;
    this.tx = tx;
    this.json = json;
    this.stream = stream;
    for (String symbol : SYMBOLS) lanes.put(symbol, new Lane(symbol));
  }

  String encode(Object o) {
    try {
      return json.writeValueAsString(o);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  <T> T decode(String s, Class<T> type) {
    try {
      return json.readValue(s, type);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private Lane lane(String symbol) {
    Lane l = lanes.get(symbol);
    if (l == null) throw new ResponseStatusException(NOT_FOUND, "Unknown symbol");
    return l;
  }

  Snapshot quote(String symbol) {
    return lane(symbol).latest;
  }

  List<Snapshot> quotes() {
    return lanes.values().stream().map(l -> l.latest).toList();
  }

  Receipt submit(String symbol, String owner, UUID key, Command c) {
    Lane l = lane(symbol);
    return l.run(() -> l.execute(owner, key, c));
  }

  Account account(String symbol, String owner) {
    Lane l = lane(symbol);
    return l.run(
        () -> {
          l.ensureLoaded();
          return new Account(
              l.book.position(owner),
              l.book.open(owner),
              db.query(
                  "select receipt from journal where symbol=? and trader=? order by seq desc limit"
                      + " 30",
                  (rs, n) -> decode(rs.getString(1), Receipt.class),
                  symbol,
                  owner));
        });
  }

  @PreDestroy
  void close() {
    lanes.values().forEach(l -> l.worker.shutdown());
  }

  private final class Lane {
    final String symbol;
    final ThreadPoolExecutor worker;
    Book book;
    volatile Snapshot latest;

    Lane(String symbol) {
      this.symbol = symbol;
      worker =
          new ThreadPoolExecutor(
              1,
              1,
              0,
              TimeUnit.MILLISECONDS,
              new ArrayBlockingQueue<>(512),
              Thread.ofPlatform().name("match-" + symbol).factory());
      ensureLoaded();
    }

    <T> T run(Supplier<T> operation) {
      try {
        return worker.submit(operation::get).get();
      } catch (RejectedExecutionException e) {
        throw new ResponseStatusException(
            TOO_MANY_REQUESTS, "Busy symbol. Retry with your original key.");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new ResponseStatusException(SERVICE_UNAVAILABLE, "Check or retry the request");
      } catch (ExecutionException e) {
        if (e.getCause() instanceof RuntimeException cause) throw cause;
        throw new IllegalStateException(e.getCause());
      }
    }

    void ensureLoaded() {
      if (book != null) return;
      Book rebuilt = new Book();
      tx.executeWithoutResult(
          status ->
              db.query(
                  con -> {
                    var s =
                        con.prepareStatement(
                            "select seq,trader,command,receipt from journal where symbol=? order by"
                                + " seq");
                    s.setString(1, symbol);
                    s.setFetchSize(1000);
                    return s;
                  },
                  (RowCallbackHandler)
                      r -> {
                        Receipt result =
                            rebuilt.apply(
                                r.getLong(1),
                                r.getString(2),
                                decode(r.getString(3), Command.class));
                        if (!result.equals(decode(r.getString(4), Receipt.class)))
                          throw new IllegalStateException(
                              "Non-deterministic replay at " + symbol + "/" + result.sequence());
                      }));
      book = rebuilt;
      latest = rebuilt.snapshot(symbol);
    }

    Receipt execute(String owner, UUID key, Command c) {
      ensureLoaded();
      try {
        Receipt receipt =
            tx.execute(
                status -> {
                  var existing =
                      db.queryForList(
                          "select command,receipt from journal where symbol=? and trader=? and"
                              + " request_id=?",
                          symbol,
                          owner,
                          key);
                  if (!existing.isEmpty()) {
                    var row = existing.getFirst();
                    if (!decode((String) row.get("command"), Command.class).equals(c))
                      throw new ResponseStatusException(CONFLICT, "Key used for different command");
                    return decode((String) row.get("receipt"), Receipt.class);
                  }
                  long seq = book.sequence() + 1;
                  Receipt result = book.apply(seq, owner, c);
                  db.update(
                      "insert into journal(symbol,seq,trader,request_id,command,receipt) values"
                          + " (?,?,?,?,?,?)",
                      symbol,
                      seq,
                      owner,
                      key,
                      encode(c),
                      encode(result));
                  if (!result.fills().isEmpty()) {
                    db.batchUpdate(
                        "insert into executions(symbol,seq,ordinal,maker,price,quantity,aggressor)"
                            + " values (?,?,?,?,?,?,?)",
                        result.fills(),
                        500,
                        (ps, f) -> {
                          ps.setString(1, symbol);
                          ps.setLong(2, seq);
                          ps.setInt(3, f.index());
                          ps.setLong(4, f.maker());
                          ps.setInt(5, f.price());
                          ps.setInt(6, f.quantity());
                          ps.setString(7, f.aggressor().name());
                        });
                    if (stream) db.update("insert into outbox values(?,?)", symbol, seq);
                  }
                  return result;
                });
        // Only publish after commit. A failed write invalidates speculative state.
        latest = book.snapshot(symbol);
        return receipt;
      } catch (ResponseStatusException e) {
        throw e;
      } catch (RuntimeException e) {
        book = null;
        throw e;
      }
    }
  }
}
