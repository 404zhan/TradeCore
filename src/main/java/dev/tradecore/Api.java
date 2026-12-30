package dev.tradecore;

import static dev.tradecore.Book.*;
import static org.springframework.http.HttpStatus.*;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class Api {
  private final Exchange exchange;
  private final JdbcTemplate db;

  Api(Exchange exchange, JdbcTemplate db) {
    this.exchange = exchange;
    this.db = db;
  }

  // Random client-held capability. Only its fingerprint goes to storage.
  static String owner(UUID key) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(key.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @GetMapping("/markets")
  public List<Snapshot> markets() {
    return exchange.quotes();
  }

  @GetMapping("/{symbol}/book")
  public Snapshot book(@PathVariable String symbol) {
    return exchange.quote(symbol);
  }

  @GetMapping("/{symbol}/account")
  public Exchange.Account account(
      @PathVariable String symbol, @RequestHeader("Trader-Key") UUID trader) {
    return exchange.account(symbol, owner(trader));
  }

  @PostMapping("/{symbol}/orders")
  public Receipt submit(
      @PathVariable String symbol,
      @RequestHeader("Trader-Key") UUID trader,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestBody Command order) {
    return exchange.submit(symbol, owner(trader), key, order);
  }

  @GetMapping("/{symbol}/trades")
  public List<Fill> trades(
      @PathVariable String symbol,
      @RequestParam(required = false) Long before,
      @RequestParam(required = false) Integer beforeIndex) {
    exchange.quote(symbol);
    return db.query(
        "select * from executions where symbol=? and (seq,ordinal)<(?,?) order by seq desc,ordinal"
            + " desc limit 100",
        (r, n) ->
            new Fill(
                r.getLong("seq"),
                r.getInt("ordinal"),
                r.getLong("maker"),
                Side.valueOf(r.getString("aggressor")),
                r.getInt("price"),
                r.getInt("quantity")),
        symbol,
        before == null ? Long.MAX_VALUE : before,
        beforeIndex == null ? 0 : beforeIndex);
  }

  @ExceptionHandler(ResponseStatusException.class)
  ProblemDetail error(ResponseStatusException e) {
    return e.getBody();
  }

  @ExceptionHandler(DataAccessException.class)
  ProblemDetail dbError() {
    return ProblemDetail.forStatusAndDetail(
        SERVICE_UNAVAILABLE, "Database unavailable. Retry with the same key.");
  }
}
