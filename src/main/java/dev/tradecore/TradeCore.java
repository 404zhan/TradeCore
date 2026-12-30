package dev.tradecore;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class TradeCore {
  public static void main(String[] args) {
    SpringApplication.run(TradeCore.class, args);
  }
}
