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
}
