package dev.tradecore;

import static dev.tradecore.Book.*;
import static dev.tradecore.Book.Side.*;
import static dev.tradecore.Book.Type.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExchangeTest {
  @Autowired Exchange exchange;
  @Autowired JdbcTemplate db;
  @Autowired ObjectMapper json;
  @Autowired TransactionTemplate tx;
  @LocalServerPort int port;
  final UUID trader = UUID.randomUUID();
  final Command order = new Command(LIMIT, BUY, 100, 3, 0);
  final HttpClient http = HttpClient.newHttpClient();

  HttpResponse<String> submit(String symbol, UUID key, String body) throws Exception {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/" + symbol + "/orders"))
            .header("Content-Type", "application/json")
            .header("Trader-Key", trader.toString())
            .header("Idempotency-Key", key.toString())
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void duplicateAndConflict() throws Exception {
    var key = UUID.randomUUID();
    var result = submit("ORBT", key, json.writeValueAsString(order));
    assertThat(result.statusCode()).isEqualTo(200);
    assertThat(submit("ORBT", key, json.writeValueAsString(order)).body()).isEqualTo(result.body());
    assertThat(
            submit("ORBT", key, json.writeValueAsString(new Command(MARKET, BUY, 0, 3, 0)))
                .statusCode())
        .isEqualTo(409);
    assertThat(exchange.account("ORBT", Api.owner(trader)).open()).hasSize(1);
  }

  @Test
  void invalidInputs() throws Exception {
    assertThat(submit("ORBT", UUID.randomUUID(), "{\"type\":\"LIMIT\",\"price\":1.1}").statusCode())
        .isEqualTo(400);
    assertThat(
            submit(
                    "ORBT",
                    UUID.randomUUID(),
                    "{\"type\":\"MARKET\",\"side\":\"BUY\",\"quantity\":0}")
                .statusCode())
        .isEqualTo(400);
    assertThat(submit("NONE", UUID.randomUUID(), json.writeValueAsString(order)).statusCode())
        .isEqualTo(404);
  }

  @Test
  void concurrentRetries() throws Exception {
    var key = UUID.randomUUID();
    var before = exchange.quote("VOLT").sequence();
    try (var pool = Executors.newFixedThreadPool(12)) {
      var jobs =
          IntStream.range(0, 40)
              .mapToObj(i -> pool.submit(() -> submit("VOLT", key, json.writeValueAsString(order))))
              .toList();
      Set<String> answers = new HashSet<>();
      for (var job : jobs) {
        var response = job.get();
        assertThat(response.statusCode()).isEqualTo(200);
        answers.add(response.body());
      }
      assertThat(answers).hasSize(1);
    }
    assertThat(exchange.quote("VOLT").sequence()).isEqualTo(before + 1);
  }

  @Test
  void recoverFromJournal() {
    String maker = trader.toString();
    exchange.submit("NOVA", maker, UUID.randomUUID(), order);
    exchange.submit("NOVA", "seller", UUID.randomUUID(), new Command(MARKET, SELL, 0, 1, 0));
    Exchange rebuilt = new Exchange(db, tx, json, false);
    try {
      assertThat(rebuilt.quotes()).isEqualTo(exchange.quotes());
      assertThat(rebuilt.account("NOVA", maker)).isEqualTo(exchange.account("NOVA", maker));
    } finally {
      rebuilt.close();
    }
  }

  @Test
  void failedInsertDiscardsSpeculativeState() {
    var before = exchange.quote("PEAK");
    UUID key = UUID.randomUUID();
    db.execute(
        "alter table journal add constraint test_fail check(request_id <> '" + key + "'::uuid)");
    try {
      assertThatThrownBy(() -> exchange.submit("PEAK", "maker", key, order))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
    } finally {
      db.execute("alter table journal drop constraint test_fail");
    }
    assertThat(exchange.quote("PEAK")).isEqualTo(before);
    assertThat(exchange.submit("PEAK", "maker", key, order).sequence())
        .isEqualTo(before.sequence() + 1);
  }

  @Test
  void realWebSocketAndHttpHistory() throws Exception {
    var snapshots = new LinkedBlockingQueue<String>();
    var ws =
        http.newWebSocketBuilder()
            .buildAsync(
                URI.create("ws://127.0.0.1:" + port + "/feed"),
                new WebSocket.Listener() {
                  final StringBuilder text = new StringBuilder();

                  public CompletionStage<?> onText(
                      WebSocket socket, CharSequence data, boolean last) {
                    text.append(data);
                    if (last) {
                      snapshots.add(text.toString());
                      text.setLength(0);
                    }
                    socket.request(1);
                    return null;
                  }
                })
            .join();
    try {
      assertThat(json.readTree(snapshots.poll(5, TimeUnit.SECONDS)).size()).isEqualTo(6);
      var maker = UUID.randomUUID();
      var seller = UUID.randomUUID();
      String host = "http://127.0.0.1:" + port + "/api/";
      var trade = exchange.submit("AXIS", maker.toString(), UUID.randomUUID(), order);
      var response =
          submit("AXIS", seller, json.writeValueAsString(new Command(MARKET, SELL, 0, 3, 0)));
      assertThat(response.statusCode()).isEqualTo(200);
      long seq = trade.sequence() + 1;
      long seen = 0;
      long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (seen < seq && System.nanoTime() < until) {
        var frame = snapshots.poll(1, TimeUnit.SECONDS);
        if (frame != null)
          for (var quote : json.readTree(frame))
            if (quote.get("symbol").asText().equals("AXIS")) seen = quote.get("sequence").asLong();
      }
      assertThat(seen).isEqualTo(seq);
      for (String path : List.of("markets", "AXIS/book", "AXIS/trades", "AXIS/account")) {
        var req =
            HttpRequest.newBuilder(URI.create(host + path))
                .header("Trader-Key", trader.toString())
                .GET()
                .build();
        var result = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).isEqualTo(200);
        if (path.endsWith("trades"))
          assertThat(json.readTree(result.body()).get(0).get("sequence").asLong()).isEqualTo(seq);
        if (path.endsWith("account"))
          assertThat(json.readTree(result.body()).at("/position/shares").asLong()).isEqualTo(-3);
      }
    } finally {
      ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
    }
  }
}
