package io.github.gkosharovdev.sagaforge.example.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.example.spring.commands.SendReceiptCommand;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The {@code sagamessages} Actuator endpoint over real HTTP behind Spring Security ({@code
 * specs/023-message-operations} contracts/actuator-endpoint.md, tasks.md T042, quickstart.md §4): a
 * receipt the mail service rejected for good is set aside; reads are open, a redelivery or discard
 * needs the {@code OPERATOR} role and records the authenticated user.
 */
@Tag("container")
class SagaMessagesEndpointWebContainerTest {

  /** Two users: {@code alice} operates messages, {@code bob} only reads. */
  @Configuration(proxyBeanMethods = false)
  static class OperatorSecurity {

    @Bean
    SecurityFilterChain actuatorSecurity(HttpSecurity http) throws Exception {
      http.authorizeHttpRequests(
              requests ->
                  requests
                      .requestMatchers(HttpMethod.POST, "/actuator/sagamessages/**")
                      .hasRole("OPERATOR")
                      .anyRequest()
                      .permitAll())
          .httpBasic(Customizer.withDefaults())
          // Actuator calls are stateless basic-auth requests with no session cookie to forge;
          // CSRF protection stays on for everything else.
          .csrf(csrf -> csrf.ignoringRequestMatchers("/actuator/**"));
      return http.build();
    }

    @Bean
    InMemoryUserDetailsManager users() {
      return new InMemoryUserDetailsManager(
          User.withUsername("alice").password("{noop}alice-pw").roles("OPERATOR").build(),
          User.withUsername("bob").password("{noop}bob-pw").roles("VIEWER").build());
    }
  }

  private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static ConfigurableApplicationContext context;
  private static String base;

  @BeforeAll
  static void start() {
    POSTGRES.start();
    context =
        new SpringApplication(OrderApplication.class, OperatorSecurity.class)
            .run(
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--saga-forge.transport.poll-interval=50ms",
                "--management.endpoint.sagamessages.access=unrestricted");
    int port = ((WebServerApplicationContext) context).getWebServer().getPort();
    base = "http://localhost:" + port + "/actuator/sagamessages";
  }

  @AfterAll
  static void stop() {
    if (context != null) {
      context.close();
    }
    POSTGRES.stop();
  }

  /**
   * Sends a receipt the mail service rejects for good and waits until it is set aside.
   *
   * @return its message id
   */
  private static String rejectedReceipt(String orderId) throws Exception {
    context
        .getBean(CustomerNotifications.class)
        .failNextReceipts(new AddressRejectedException("no such mailbox"), 1);
    IdempotencyKey key = IdempotencyKey.of("receipt", orderId);
    new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
        .executeWithoutResult(
            status ->
                context.getBean(CommandGateway.class).send(new SendReceiptCommand(orderId), key));
    String messageId = CommandId.keyed(SendReceiptCommand.class, key).value();
    await(
        () -> {
          try {
            return get("/" + messageId).body().contains("\"status\":\"SET_ASIDE\"");
          } catch (Exception failure) {
            return false;
          }
        },
        "the receipt to be set aside");
    return messageId;
  }

  private static HttpResponse<String> get(String path) throws Exception {
    return HTTP.send(
        HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<String> post(
      String messageId, String action, String body, String user, String password) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(base + "/" + messageId + "/" + action))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    if (user != null) {
      request.header(
          "Authorization",
          "Basic "
              + Base64.getEncoder()
                  .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8)));
    }
    return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<String> asAlice(String messageId, String action) throws Exception {
    return post(messageId, action, "{\"reason\":\"mail address corrected\"}", "alice", "alice-pw");
  }

  private static void await(BooleanSupplier condition, String what) throws InterruptedException {
    long deadline = System.nanoTime() + 15_000_000_000L;
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("timed out waiting for " + what);
      }
      Thread.sleep(25);
    }
  }

  @Test
  @DisplayName(
      "the set-aside receipt is listed with its reason, its sender's reaction and its payload")
  void listsSetAside() throws Exception {
    String messageId = rejectedReceipt("order-msg-1");

    HttpResponse<String> listing =
        get("?payloadType=" + SendReceiptCommand.class.getName() + "&limit=500");

    assertThat(listing.statusCode()).isEqualTo(200);
    assertThat(listing.body())
        .contains("\"messageId\":\"" + messageId + "\"")
        .contains("\"setAsideReason\":\"FINAL_FAILURE\"")
        .contains("\"senderReaction\":\"ANNOUNCED\"")
        .doesNotContain("\"payload\"");
    assertThat(get("/" + messageId).body()).contains("\"orderId\":\"order-msg-1\"");
    assertThat(get("/no-such-message").statusCode()).isEqualTo(404);
  }

  @Test
  @DisplayName("alice redelivers the receipt: it is mailed once, CONSUMED, alice recorded")
  void operatorRedelivers() throws Exception {
    String messageId = rejectedReceipt("order-msg-2");

    HttpResponse<String> response = asAlice(messageId, "redeliver");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"result\":\"APPLIED\"");
    CustomerNotifications notifications = context.getBean(CustomerNotifications.class);
    await(() -> notifications.receipts().contains("order-msg-2"), "the receipt to be mailed");
    await(
        () -> {
          try {
            return get("/" + messageId).body().contains("\"status\":\"CONSUMED\"");
          } catch (Exception failure) {
            return false;
          }
        },
        "the receipt to be consumed");
    assertThat(get("/" + messageId).body())
        .contains("\"action\":\"REDELIVERED\"")
        .contains("\"operator\":\"alice\"");
    assertThat(notifications.receipts()).containsOnlyOnce("order-msg-2");
  }

  @Test
  @DisplayName("alice discards a receipt: CANCELLED, never mailed, and a redelivery is refused 409")
  void operatorDiscards() throws Exception {
    String messageId = rejectedReceipt("order-msg-3");

    HttpResponse<String> response = asAlice(messageId, "discard");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(get("/" + messageId).body())
        .contains("\"status\":\"CANCELLED\"")
        .contains("\"action\":\"DISCARDED\"");
    HttpResponse<String> again = asAlice(messageId, "redeliver");
    assertThat(again.statusCode()).isEqualTo(409);
    assertThat(again.body())
        .contains("\"reason\":\"WRONG_STATUS\"")
        .contains("\"status\":\"CANCELLED\"");
    assertThat(context.getBean(CustomerNotifications.class).receipts())
        .doesNotContain("order-msg-3");
  }

  @Test
  @DisplayName(
      "anonymous 401, a reader 403, no reason 400, an unknown message 404; nothing changes")
  void refusals() throws Exception {
    String messageId = rejectedReceipt("order-msg-4");

    assertThat(post(messageId, "redeliver", "{\"reason\":\"x\"}", null, null).statusCode())
        .isEqualTo(401);
    assertThat(post(messageId, "redeliver", "{\"reason\":\"x\"}", "bob", "bob-pw").statusCode())
        .isEqualTo(403);
    assertThat(post(messageId, "redeliver", "{}", "alice", "alice-pw").statusCode()).isEqualTo(400);
    assertThat(asAlice("no-such-message", "discard").statusCode()).isEqualTo(404);
    assertThat(get("/" + messageId).body()).contains("\"status\":\"SET_ASIDE\"");
  }
}
