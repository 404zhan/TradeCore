package dev.tradecore;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "STREAM_TRADES", havingValue = "true")
class Publisher {
  private final JdbcTemplate db;
  private final KafkaTemplate<String, String> kafka;

  Publisher(JdbcTemplate db, KafkaTemplate<String, String> kafka) {
    this.db = db;
    this.kafka = kafka;
  }

  @Scheduled(fixedDelay = 200)
  @Transactional
  public void flush() {
    var pending =
        db.queryForList(
            "select o.symbol,o.seq,j.receipt from outbox o join journal j using(symbol,seq) order"
                + " by o.seq,o.symbol limit 50 for update of o");
    for (var row : pending) {
      String symbol = (String) row.get("symbol");
      try {
        kafka.send("tradecore.fills", symbol, (String) row.get("receipt")).get(5, TimeUnit.SECONDS);
      } catch (Exception e) {
        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        org.slf4j.LoggerFactory.getLogger(Publisher.class)
            .warn("Publication deferred for {} #{}", symbol, row.get("seq"));
        break;
      }
      db.update("delete from outbox where symbol=? and seq=?", symbol, row.get("seq"));
    }
  }
}
