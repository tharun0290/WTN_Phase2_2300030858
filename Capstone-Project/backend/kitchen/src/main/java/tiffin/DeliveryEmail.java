package tiffin;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

record DeliveryNotice(long customer, long orderId) {}

@Service
@Profile({ "demo", "notification" })
@EnableAsync
@Slf4j
class DeliveryEmail {
  private final Accounts accounts;
  private final Orders orders;
  private final String key, from;
  private final HttpClient client;
  private final ObjectMapper json;

  @org.springframework.beans.factory.annotation.Autowired
  DeliveryEmail(Accounts accounts, Orders orders, ObjectMapper json,
      @Value("${RESEND_API_KEY:}") String key, @Value("${MAIL_FROM:}") String from) {
    this(accounts, orders, json, key, from,
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
  }

  DeliveryEmail(Accounts accounts, Orders orders, ObjectMapper json,
      String key, String from, HttpClient client) {
    this.accounts = accounts;
    this.orders = orders;
    this.json = json;
    this.key = key;
    this.from = from;
    this.client = client;
  }

  @Async
  @TransactionalEventListener
  public void send(DeliveryNotice notice) {
    if (key.isBlank() || from.isBlank()) return;
    try {
      var order = orders.findById(notice.orderId()).orElseThrow();
      if (order.customerId != notice.customer() || !"DELIVERED".equals(order.stage)) return;
      String email = accounts.findById(order.customerId).orElseThrow().email;
      if (email.toLowerCase(Locale.ROOT).endsWith(".test")) return;
      String subject = "Your Tibista order #" + order.id + " has been delivered";
      String body = subject + ".\n\nEnjoy your meal! You can rate your order in Tibista.\n\n"
          + "If you haven't received it, please contact the restaurant.\n\nTeam Tibista";
      String payload = json.writeValueAsString(Map.of(
          "from", from, "to", List.of(email), "subject", subject, "text", body));
      var request = HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
          .timeout(Duration.ofSeconds(10))
          .header("Authorization", "Bearer " + key)
          .header("Content-Type", "application/json")
          .header("Idempotency-Key", "tibista-delivered-" + order.id + "-" + order.created)
          .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
      int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
      if (status / 100 != 2) log.warn("Delivery email for order {} returned HTTP {}", order.id, status);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      log.warn("Delivery email interrupted for order {}", notice.orderId());
    } catch (Exception ex) {
      log.warn("Delivery email failed for order {} ({})", notice.orderId(), ex.getClass().getSimpleName());
    }
  }
}
