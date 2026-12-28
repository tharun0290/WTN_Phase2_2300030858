package tiffin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class DeliveryEmailTest {
  @Test
  void onlyDeliveryRequestsMail() {
    var events = mock(ApplicationEventPublisher.class);
    var service = new NotificationService(mock(Alerts.class), events);
    service.record(new Change(5, 7, "ON_THE_WAY"));
    verifyNoInteractions(events);
    service.record(new Change(5, 7, "DELIVERED"));
    verify(events).publishEvent(new DeliveryNotice(5, 7));
  }

  @Test
  void protectsRecipientAndHandlesProviderFailure() throws Exception {
    var orders = mock(Orders.class);
    var accounts = mock(Accounts.class);
    var http = mock(HttpClient.class);
    var json = spy(new ObjectMapper());
    var mail = new DeliveryEmail(accounts, orders, json, "dummy", "sender@example.org", http);
    var p = new Purchase();
    p.id = 7L;
    p.customerId = 5;
    p.created = 123;
    p.stage = "DELIVERED";
    when(orders.findById(7L)).thenReturn(Optional.of(p));
    var customer = new Account();
    customer.email = "customer@tibista.test";
    when(accounts.findById(5L)).thenReturn(Optional.of(customer));
    var notice = new DeliveryNotice(5, 7);
    mail.send(notice);
    customer.email = "customer@example.org";
    mail.send(new DeliveryNotice(6, 7));
    new DeliveryEmail(accounts, orders, json, "", "", http).send(notice);
    verifyNoInteractions(http);
    when(http.send(any(), any())).thenThrow(new IOException());
    assertDoesNotThrow(() -> mail.send(notice));
    verify(json).writeValueAsString(argThat(data ->
        ((java.util.Map<?, ?>) data).get("to").equals(java.util.List.of(customer.email))));
    verify(http).send(argThat(req -> req.headers().firstValue("Idempotency-Key")
        .orElseThrow().equals("tibista-delivered-7-123")), any());
    assertEquals("DELIVERED", p.stage);
  }
}
