package io.github.gkosharovdev.sagaforge.spring.modulith;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.command.ScheduledCommandId;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.spring.SpringSetup;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.ChargeCard;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.FulfilmentSaga;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.OrderPlaced;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportAcceptanceSuite;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * SC-008, setup 3 (tasks.md T073): Spring Boot with Spring Modulith's JDBC event publication
 * registry. The registry holds the messages; Saga Forge's delivery records hold no payload
 * (FR-028a).
 */
@Tag("container")
class ModulithInteropAcceptanceContainerTest extends TransportAcceptanceSuite {

  @Override
  protected Setup newSetup() {
    return new SpringSetup(true);
  }

  @Test
  @DisplayName(
      "FR-028a: one outbox - payloads in the registry, completed there; delivery records without payload")
  void oneOutbox() {
    SpringSetup spring = (SpringSetup) setup;
    assertThat(spring.context().getBean(MessageStore.class))
        .isInstanceOf(ModulithMessageStore.class);

    setup.publish(new OrderPlaced("o-1"));
    await(() -> setup.hasInstance(FulfilmentSaga.class, "RUNNING"), WAIT, "the saga to start");
    awaitQuiet();

    List<Map<String, Object>> records =
        spring.jdbc().queryForList("SELECT payload, external_ref, status FROM saga_message_store");
    assertThat(records)
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.get("payload")).isNull();
              assertThat(row.get("external_ref")).isNotNull();
              assertThat(row.get("status")).isEqualTo("CONSUMED");
            });
    List<Map<String, Object>> publications =
        spring
            .jdbc()
            .queryForList(
                "SELECT id::text AS id, listener_id, completion_date FROM event_publication");
    assertThat(publications)
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.get("id")).isEqualTo(records.get(0).get("external_ref"));
              assertThat(row.get("listener_id")).isEqualTo(ModulithMessageStore.TARGET.getValue());
              assertThat(row.get("completion_date")).isNotNull();
            });
  }

  @Test
  @DisplayName(
      "021 (T023): a keyed outbox command sent three times is one publication, one delivery record"
          + " and one handling")
  void keyedSendIsStoredOnce() {
    SpringSetup spring = (SpringSetup) setup;
    CommandGateway gateway = spring.context().getBean(CommandGateway.class);
    IdempotencyKey key = IdempotencyKey.of("request-42");

    gateway.send(new ChargeCard("i-1"), key);
    gateway.send(new ChargeCard("i-1"), key);
    gateway.send(new ChargeCard("i-1"), key);
    await(() -> !setup.cards().charges().isEmpty(), WAIT, "the charge");
    awaitQuiet();

    List<Map<String, Object>> records =
        spring
            .jdbc()
            .queryForList(
                "SELECT message_id, external_ref FROM saga_message_store WHERE kind = 'COMMAND'");
    assertThat(records)
        .singleElement()
        .satisfies(
            row ->
                assertThat(row.get("message_id"))
                    .isEqualTo(CommandId.keyed(ChargeCard.class, key).value()));
    assertThat(spring.registryRows())
        .filteredOn(row -> row.get("id").toString().equals(records.get(0).get("external_ref")))
        .hasSize(1);
    assertThat(spring.registryRows())
        .hasSize(spring.jdbc().queryForList("SELECT 1 FROM saga_message_store").size());
    assertThat(setup.cards().charges()).hasSize(1);
  }

  @Test
  @DisplayName("021 (T041): rescheduling under interop is refused, like scheduling")
  void rescheduleIsRefused() {
    MessageStore store = ((SpringSetup) setup).context().getBean(MessageStore.class);

    assertThatThrownBy(() -> store.reschedule(null, "m-1", Instant.now(), Instant.now()))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessageContaining("cannot reschedule message m-1");
    CommandGateway gateway = ((SpringSetup) setup).context().getBean(CommandGateway.class);
    assertThatThrownBy(
            () ->
                gateway.reschedule(
                    ScheduledCommandId.of(ChargeCard.class, IdempotencyKey.of("k")), Instant.now()))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
