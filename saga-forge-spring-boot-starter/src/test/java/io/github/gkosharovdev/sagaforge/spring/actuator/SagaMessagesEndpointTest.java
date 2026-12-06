package io.github.gkosharovdev.sagaforge.spring.actuator;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.operations.InstanceCounts;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaderLease;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.NewMessage;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeProperties;
import io.github.gkosharovdev.sagaforge.transport.inmemory.InMemoryTransport;
import io.github.gkosharovdev.sagaforge.transport.inmemory.LeadershipSettings;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * The {@code sagamessages} endpoint ({@code specs/023-message-operations}
 * contracts/actuator-endpoint.md), invoked through the endpoint bean over the in-memory transport's
 * operator API.
 */
class SagaMessagesEndpointTest {

  /** A payload the in-memory store keeps as it is. */
  record Receipt(String orderId) {}

  private static final Instant T0 = Instant.parse("2026-12-06T10:00:00Z");

  private final InMemoryMessageStore store = new InMemoryMessageStore();
  private final InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
  private final InMemoryTransport transport =
      InMemoryTransport.builder().messageStore(store).transactions(boundary).build();
  private final MessageOperations operations = transport.queries();
  private final SagaMessagesEndpoint endpoint =
      new SagaMessagesEndpoint(() -> Optional.of(operations), () -> "unused");

  private static SecurityContext as(String name) {
    return new SecurityContext() {
      @Override
      public Principal getPrincipal() {
        return name == null ? null : () -> name;
      }

      @Override
      public boolean isUserInRole(String role) {
        return false;
      }
    };
  }

  private static NewMessage event(String id) {
    return new NewMessage(
        id,
        MessageKind.EVENT,
        Receipt.class.getName(),
        new Receipt("o-" + id),
        null,
        "order:" + id,
        "OrderSaga",
        "s-1",
        T0);
  }

  private static NewMessage sagaCommand(String sagaId) {
    CommandId commandId = CommandId.of(sagaId, "pay", Receipt.class.getName(), 1);
    return new NewMessage(
        commandId.value(),
        MessageKind.COMMAND,
        Receipt.class.getName(),
        new Receipt("o-c"),
        commandId,
        "saga:" + sagaId,
        null,
        null,
        T0);
  }

  /** Appends {@code message}, leases it and sets it aside with {@code reaction}. */
  private String setAside(NewMessage message, CommandFailureReaction reaction) {
    inTransaction(tx -> store.append(tx, List.of(message)));
    LeaderLease lease =
        store
            .leaderElection()
            .current()
            .orElseGet(
                () ->
                    store
                        .leaderElection()
                        .tryAcquire("c", "host", T0, Duration.ofDays(1))
                        .orElseThrow());
    store.lease(lease, T0, Duration.ofMinutes(5), 10);
    inTransaction(
        tx ->
            store.setAside(
                tx,
                "c",
                message.messageId(),
                new DeliveryFailure("com.example.Down", "receipt service down", T0),
                "MAX_ATTEMPTS",
                reaction));
    return message.messageId();
  }

  private void inTransaction(java.util.function.Consumer<LocalTransaction> work) {
    LocalTransaction tx = boundary.begin();
    work.accept(tx);
    tx.commit();
  }

  @Test
  @DisplayName("list and view render the contract's fields; 404 for an unknown message")
  void listAndView() {
    String id = setAside(event("a"), null);

    WebEndpointResponse<Map<String, Object>> page =
        endpoint.list(null, null, null, null, null, null, null, null);
    WebEndpointResponse<Map<String, Object>> view = endpoint.view(id);

    assertThat(page.getStatus()).isEqualTo(200);
    assertThat(page.getBody().get("next")).isNull();
    assertThat(page.getBody().get("messages"))
        .asInstanceOf(InstanceOfAssertFactories.LIST)
        .singleElement()
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("messageId", id)
        .containsEntry("kind", "EVENT")
        .containsEntry("payloadType", Receipt.class.getName())
        .containsEntry("orderingKey", "order:a")
        .containsEntry("status", "SET_ASIDE")
        .containsEntry("attempts", 1)
        .containsEntry("setAsideAt", T0.toString())
        .containsEntry("setAsideReason", "MAX_ATTEMPTS")
        .containsEntry("sourceSaga", Map.of("type", "OrderSaga", "id", "s-1"))
        .containsEntry("sagaId", null)
        .containsEntry("senderReaction", null)
        .containsEntry("operatorAction", null)
        .doesNotContainKey("payload");
    assertThat(view.getBody()).containsEntry("payload", new Receipt("o-a"));
    assertThat(endpoint.view("nope").getStatus()).isEqualTo(WebEndpointResponse.STATUS_NOT_FOUND);
  }

  @Test
  @DisplayName("list parameters: filters, cursor round trip, 400 for bad input")
  void listParameters() {
    setAside(event("a"), null);
    setAside(event("b"), null);
    setAside(sagaCommand("s-9"), CommandFailureReaction.SENDER_REACTED);

    WebEndpointResponse<Map<String, Object>> first =
        endpoint.list(null, null, null, null, null, null, 2, null);
    String next = (String) first.getBody().get("next");

    assertThat(next).isNotNull();
    assertThat(endpoint.list(null, null, null, null, null, null, 2, next).getBody().get("messages"))
        .asInstanceOf(InstanceOfAssertFactories.LIST)
        .hasSize(1);
    assertThat(endpoint.list(null, "COMMAND", null, null, null, null, null, null).getBody())
        .extractingByKey("messages")
        .asInstanceOf(InstanceOfAssertFactories.LIST)
        .singleElement()
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("sagaId", "s-9")
        .containsEntry("senderReaction", "SENDER_REACTED");
    assertThat(
            endpoint
                .list(new String[] {"CONSUMED,CANCELLED"}, null, null, null, null, null, null, null)
                .getBody()
                .get("messages"))
        .asInstanceOf(InstanceOfAssertFactories.LIST)
        .isEmpty();
    assertThat(
            endpoint
                .list(new String[] {"ASLEEP"}, null, null, null, null, null, null, null)
                .getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_BAD_REQUEST);
    assertThat(endpoint.list(null, "LETTER", null, null, null, null, null, null).getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_BAD_REQUEST);
    assertThat(endpoint.list(null, null, null, "OrderSaga", null, null, null, null).getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_BAD_REQUEST);
    assertThat(endpoint.list(null, null, null, null, null, null, 501, null).getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_BAD_REQUEST);
    assertThat(endpoint.list(null, null, null, null, null, null, null, "nope").getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_BAD_REQUEST);
  }

  @Test
  @DisplayName("redeliver: 401 without a principal, 400 for bad input, 404, 409, else applied")
  void redeliver() {
    String id = setAside(event("a"), null);
    String reacted = setAside(sagaCommand("s-9"), CommandFailureReaction.SENDER_REACTED);

    assertThat(endpoint.act(as(null), id, "redeliver", "fixed").getStatus()).isEqualTo(401);
    assertThat(endpoint.act(as("alice"), id, "explode", "fixed").getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_BAD_REQUEST);
    assertThat(endpoint.act(as("alice"), id, "redeliver", " ").getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_BAD_REQUEST);
    assertThat(endpoint.act(as("alice"), "nope", "redeliver", "fixed").getBody())
        .containsEntry("reason", "NOT_FOUND");
    assertThat(endpoint.act(as("alice"), "nope", "redeliver", "fixed").getStatus())
        .isEqualTo(WebEndpointResponse.STATUS_NOT_FOUND);

    WebEndpointResponse<Map<String, Object>> applied =
        endpoint.act(as("alice"), id, "redeliver", "receipt service restored");
    WebEndpointResponse<Map<String, Object>> refused =
        endpoint.act(as("alice"), reacted, "redeliver", "try again");

    assertThat(applied.getStatus()).isEqualTo(200);
    assertThat(applied.getBody()).containsEntry("result", "APPLIED");
    assertThat(applied.getBody().get("message"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("status", "UNCONSUMED")
        .extractingByKey("operatorAction")
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("action", "REDELIVERED")
        .containsEntry("operator", "alice")
        .containsEntry("reason", "receipt service restored");
    assertThat(refused.getStatus()).isEqualTo(409);
    assertThat(refused.getBody())
        .containsEntry("result", "NOT_APPLIED")
        .containsEntry("reason", "SENDER_REACTED")
        .containsEntry("status", "SET_ASIDE")
        .containsEntry("sagaId", "s-9");
  }

  @Test
  @DisplayName("discard: applied once, then 409 with the message's new status")
  void discard() {
    String id = setAside(sagaCommand("s-9"), CommandFailureReaction.SENDER_REACTED);

    WebEndpointResponse<Map<String, Object>> applied =
        endpoint.act(as("alice"), id, "discard", "never run this");
    WebEndpointResponse<Map<String, Object>> again =
        endpoint.act(as("alice"), id, "discard", "again");

    assertThat(applied.getStatus()).isEqualTo(200);
    assertThat(applied.getBody().get("message"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("status", "CANCELLED");
    assertThat(again.getStatus()).isEqualTo(409);
    assertThat(again.getBody())
        .containsEntry("reason", "WRONG_STATUS")
        .containsEntry("status", "CANCELLED");
  }

  @Test
  @DisplayName("discarding the only set-aside message clears the health's set-aside count")
  void discardClearsAttention() {
    String id = setAside(event("a"), null);
    SagaForgeHealthIndicator health =
        new SagaForgeHealthIndicator(
            transport.queries(),
            transport::leadership,
            LeadershipSettings.defaults().leaseDuration(),
            Clock.systemUTC(),
            Optional::<InstanceCounts>empty);
    Object before = health.health().getDetails().get("setAside");

    endpoint.act(as("alice"), id, "discard", "never run this");

    assertThat(before).isEqualTo(1);
    assertThat(health.health().getDetails()).doesNotContainKey("setAside");
  }

  @Test
  @DisplayName("without an operator API every operation answers 503 and says why")
  void unavailable() {
    SagaMessagesEndpoint none =
        new SagaMessagesEndpoint(Optional::empty, () -> SagaMessagesEndpointConfiguration.MODULITH);

    assertThat(none.list(null, null, null, null, null, null, null, null).getStatus())
        .isEqualTo(503);
    assertThat(none.view("m-1").getStatus()).isEqualTo(503);
    assertThat(none.act(as("alice"), "m-1", "discard", "x").getBody())
        .containsEntry("error", SagaMessagesEndpointConfiguration.MODULITH);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(SagaForgeProperties.class)
  static class Properties {}

  @Test
  @DisplayName(
      "registered when exposed; 503 with no transport; absent when access is NONE; read-only by"
          + " default")
  void registration() {
    ApplicationContextRunner runner =
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SagaMessagesEndpointConfiguration.class))
            .withUserConfiguration(Properties.class)
            .withPropertyValues("management.endpoints.web.exposure.include=sagamessages");

    runner
        .withBean(MessageOperations.class, () -> operations)
        .run(
            context -> {
              assertThat(context).hasSingleBean(SagaMessagesEndpoint.class);
              assertThat(
                      context
                          .getBean(SagaMessagesEndpoint.class)
                          .list(null, null, null, null, null, null, null, null)
                          .getStatus())
                  .isEqualTo(200);
            });
    runner.run(
        context ->
            assertThat(
                    context
                        .getBean(SagaMessagesEndpoint.class)
                        .list(null, null, null, null, null, null, null, null)
                        .getBody())
                .containsEntry("error", SagaMessagesEndpointConfiguration.NO_TRANSPORT));
    runner
        .withPropertyValues("management.endpoint.sagamessages.access=NONE")
        .run(context -> assertThat(context).doesNotHaveBean(SagaMessagesEndpoint.class));
  }
}
