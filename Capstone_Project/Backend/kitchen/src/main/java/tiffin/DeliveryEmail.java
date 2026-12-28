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
  private final boolean brevo;
  private final HttpClient client;
  private final ObjectMapper json;

  @org.springframework.beans.factory.annotation.Autowired
  DeliveryEmail(Accounts accounts, Orders orders, ObjectMapper json,
      @Value("${RESEND_API_KEY:}") String key, @Value("${MAIL_FROM:}") String from,
      @Value("${BREVO_API_KEY:}") String brevoKey, @Value("${BREVO_FROM:}") String sender) {
    this(accounts, orders, json, key, from, brevoKey, sender,
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
  }

  DeliveryEmail(Accounts accounts, Orders orders, ObjectMapper json,
      String key, String from, String brevoKey, String sender, HttpClient client) {
    this.accounts = accounts;
    this.orders = orders;
    this.json = json;
    this.brevo = !brevoKey.isBlank() || !sender.isBlank();
    this.key = brevo ? brevoKey.trim() : key;
    this.from = brevo ? sender.trim() : from;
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
      String deliveryId = "tibista-delivered-" + order.id + "-" + order.created;
      String payload = json.writeValueAsString(brevo ? Map.of(
          "sender", Map.of("name", "Tibista", "email", from),
          "to", List.of(Map.of("email", email)), "subject", subject, "textContent", body,
          "headers", Map.of("idempotencyKey", UUID.nameUUIDFromBytes(
              deliveryId.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString()))
          : Map.of("from", from, "to", List.of(email), "subject", subject, "text", body));
      var builder = brevo
          ? HttpRequest.newBuilder(URI.create("https://api.brevo.com/v3/smtp/email"))
              .header("api-key", key)
          : HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
              .header("Authorization", "Bearer " + key).header("Idempotency-Key", deliveryId);
      var request = builder
          .timeout(Duration.ofSeconds(10))
          .header("Content-Type", "application/json")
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
