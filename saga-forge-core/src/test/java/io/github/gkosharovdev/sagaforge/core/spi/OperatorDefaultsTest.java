package io.github.gkosharovdev.sagaforge.core.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorActionKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The default methods {@code specs/023-message-operations} adds to released SPIs: older
 * implementations still compile and behave as before.
 */
class OperatorDefaultsTest {

  private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

  @Test
  @DisplayName("the reaction overload of a pre-023 receiver calls the 012 method with UNKNOWN")
  void receiverOverload() {
    List<CommandFailureReaction> passed = new ArrayList<>();
    LocalTransaction tx = null;
    CommandReceiver legacy =
        new CommandReceiver() {
          @Override
          public void receive(OutboxCommand delivery) {}

          @Override
          public void receiveFailure(CommandFailure failure, Consumer<LocalTransaction> callback) {
            callback.accept(tx);
          }
        };
    CommandFailure report =
        new CommandFailure(
            CommandId.of("saga-1", "pay", "com.example.Pay", 1),
            FailureClassification.FINAL,
            "com.example.Declined",
            1);
    legacy.receiveFailure(report, (LocalTransaction t, CommandFailureReaction r) -> passed.add(r));
    assertThat(passed).containsExactly(CommandFailureReaction.UNKNOWN);
  }

  @Test
  @DisplayName("a pre-023 store refuses operator writes and drops the reaction on set-aside")
  void storeDefaults() {
    List<String> calls = new ArrayList<>();
    InvocationHandler handler =
        (proxy, method, args) -> {
          if (method.isDefault()) {
            return InvocationHandler.invokeDefault(proxy, method, args);
          }
          calls.add(method.getName() + "/" + args.length);
          return null;
        };
    MessageStore legacy =
        (MessageStore)
            Proxy.newProxyInstance(
                MessageStore.class.getClassLoader(), new Class<?>[] {MessageStore.class}, handler);
    OperatorAction action =
        new OperatorAction(OperatorActionKind.REDELIVERED, "alice", "fixed", NOW);
    assertThatThrownBy(() -> legacy.redeliver("m-1", action, NOW))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> legacy.discard("m-1", action, NOW))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () ->
                legacy.setAside(
                    null,
                    "c",
                    "m-1",
                    new DeliveryFailure("X", null, NOW),
                    "MAX_ATTEMPTS",
                    CommandFailureReaction.IGNORED))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessageContaining("cannot set a message aside in a transaction");
  }
}
