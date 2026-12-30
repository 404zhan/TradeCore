package dev.tradecore;

import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/** Coalesced public snapshots. A slow socket can skip ticks without blocking a matching lane. */
@Configuration
@EnableWebSocket
class Feed extends TextWebSocketHandler implements WebSocketConfigurer {
  private final Exchange exchange;
  private final ExecutorService writers = Executors.newVirtualThreadPerTaskExecutor();
  private final ConcurrentMap<WebSocketSession, Client> clients = new ConcurrentHashMap<>();

  private static final class Client {
    final AtomicBoolean sending = new AtomicBoolean();
    volatile String last;
  }

  Feed(Exchange exchange) {
    this.exchange = exchange;
  }

  @Override
  public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    registry.addHandler(this, "/feed");
  }

  @Override
  public void afterConnectionEstablished(WebSocketSession s) {
    clients.put(s, new Client());
  }

  @Override
  public void afterConnectionClosed(WebSocketSession s, CloseStatus status) {
    clients.remove(s);
  }

  @Scheduled(fixedDelay = 100)
  public void tick() {
    if (clients.isEmpty()) return;
    String payload = exchange.encode(exchange.quotes());
    TextMessage message = new TextMessage(payload);
    clients.forEach(
        (session, client) -> {
          if (payload.equals(client.last) || !client.sending.compareAndSet(false, true)) return;
          writers.execute(
              () -> {
                try {
                  session.sendMessage(message);
                  client.last = payload;
                } catch (Exception ex) {
                  clients.remove(session);
                  try {
                    session.close();
                  } catch (Exception ignored) {
                  }
                } finally {
                  client.sending.set(false);
                }
              });
        });
  }

  @PreDestroy
  void stop() {
    writers.shutdown();
  }
}
