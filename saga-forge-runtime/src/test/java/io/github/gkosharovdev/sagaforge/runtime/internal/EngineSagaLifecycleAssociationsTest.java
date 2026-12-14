package io.github.gkosharovdev.sagaforge.runtime.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.execution.fixtures.inprocess.ThreeStepSaga;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaFailed;
import io.github.gkosharovdev.sagaforge.core.spi.SagaFailure;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link EngineSagaLifecycle}'s associations: {@code associate}, {@code associations}, {@code
 * addedAssociations} and {@code keepAssociations} ({@code specs/025-additional-associations} T005,
 * data-model.md "Lifecycle working copy").
 */
class EngineSagaLifecycleAssociationsTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String ORDER = "order-1";

  private final InMemoryStorageProvider storage = new InMemoryStorageProvider();
  private final AtomicInteger sagaIds = new AtomicInteger();
  private final TimeAndIdentity sources =
      new TimeAndIdentity(
          Clock.fixed(NOW, ZoneOffset.UTC), () -> "saga-" + sagaIds.incrementAndGet(), () -> "uow");
  private final EngineSagaLifecycle lifecycle =
      new EngineSagaLifecycle(SagaModel.of(ThreeStepSaga.class), storage, sources);

  private String started() {
    return lifecycle.start(ThreeStepSaga.class, "orderId", ORDER).sagaId();
  }

  @Test
  @DisplayName("associate adds to the working copy and to the added associations")
  void associateAdds() {
    started();

    assertThat(lifecycle.associate("requestId", "r-1")).isTrue();

    assertThat(lifecycle.current().associations())
        .containsExactlyEntriesOf(Map.of("orderId", ORDER, "requestId", "r-1"));
    assertThat(lifecycle.addedAssociations()).containsExactlyEntriesOf(Map.of("requestId", "r-1"));
  }

  @Test
  @DisplayName("the same value again, also the start association, is a no-op")
  void sameValueNoOp() {
    started();
    lifecycle.associate("requestId", "r-1");

    assertThat(lifecycle.associate("requestId", "r-1")).isFalse();
    assertThat(lifecycle.associate("orderId", ORDER)).isFalse();

    assertThat(lifecycle.addedAssociations()).containsExactlyEntriesOf(Map.of("requestId", "r-1"));
  }

  @Test
  @DisplayName("another value names the saga type, instance, property and both values")
  void otherValueRefused() {
    String sagaId = started();

    assertThatThrownBy(() -> lifecycle.associate("orderId", "order-2"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(ThreeStepSaga.class.getName())
        .hasMessageContaining(sagaId)
        .hasMessageContaining("orderId=" + ORDER)
        .hasMessageContaining("orderId=order-2");
    assertThat(lifecycle.addedAssociations()).isEmpty();
  }

  @Test
  @DisplayName("associations() is live; empty before an instance is held")
  void associationsLive() {
    assertThat(lifecycle.associations()).isEmpty();
    started();
    Map<String, String> before = Map.copyOf(lifecycle.associations());

    lifecycle.associate("requestId", "r-1");

    assertThat(before).containsOnlyKeys("orderId");
    assertThat(lifecycle.associations()).containsOnlyKeys("orderId", "requestId");
  }

  @Test
  @DisplayName("associate needs an active instance")
  void needsActiveInstance() {
    assertThatThrownBy(() -> lifecycle.associate("requestId", "r-1"))
        .isInstanceOf(IllegalStateException.class);
    String sagaId = started();
    lifecycle.fail(
        sagaId, SagaFailure.of(ThreeStepSaga.START_STEP, new IllegalStateException("boom"), NOW));

    assertThatThrownBy(() -> lifecycle.associate("requestId", "r-1"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("FAILED");
  }

  @Test
  @DisplayName("keepAssociations adds absent ones, skips equal ones, reports a differing one")
  void keepAssociations() {
    started();
    lifecycle.associate("requestId", "r-1");

    Map<String, String> notKept =
        lifecycle.keepAssociations(
            Map.of("requestId", "r-1", "orderId", "order-2", "claimId", "c-1"));

    assertThat(notKept).containsExactlyEntriesOf(Map.of("orderId", "order-2"));
    assertThat(lifecycle.current().associations())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("orderId", ORDER, "requestId", "r-1", "claimId", "c-1"));
  }

  @Test
  @DisplayName("an outcome event built after keepAssociations carries every association")
  void outcomeCarriesKept() {
    String sagaId = started();
    lifecycle.drain(sagaId);
    lifecycle.keepAssociations(Map.of("requestId", "r-1"));
    lifecycle.fail(
        sagaId, SagaFailure.of(ThreeStepSaga.START_STEP, new IllegalStateException("boom"), NOW));

    assertThat(lifecycle.drain(sagaId).outcome())
        .get()
        .isInstanceOfSatisfying(
            SagaFailed.class,
            failed ->
                assertThat(failed.associations())
                    .containsExactlyInAnyOrderEntriesOf(
                        Map.of("orderId", ORDER, "requestId", "r-1")));
  }
}
