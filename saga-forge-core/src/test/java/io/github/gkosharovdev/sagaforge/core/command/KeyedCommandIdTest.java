package io.github.gkosharovdev.sagaforge.core.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The keyed {@code CommandId} (specs/021-sender-command-identity, contracts/gateway-and-identity.md
 * "CommandId", research R2, R3).
 */
class KeyedCommandIdTest {

  static final class SendReminder {}

  /**
   * Golden values, computed independently of this implementation (an MD5 version 3 UUID over the
   * namespace and name in research R2). Changing them frees every retained key: never update them.
   */
  @Test
  void goldenValues() {
    assertThat(CommandId.keyed(String.class, IdempotencyKey.of("request-42")).value())
        .isEqualTo("57851cd5-9cfd-3088-9f8c-956826057dc9");
    assertThat(CommandId.keyed(Integer.class, IdempotencyKey.of("booking-7", "2027-01-10")).value())
        .isEqualTo("499a72a5-6332-3b0d-92ff-308fe39836ba");
    assertThat(CommandId.keyed(SendReminder.class, IdempotencyKey.of("ü-ключ")).value())
        .isEqualTo("6b369586-0ac0-37c9-8479-8f30d3325d04");
  }

  @Test
  void isAnUnscopedVersion3Uuid() {
    CommandId id = CommandId.keyed(SendReminder.class, IdempotencyKey.of("k"));

    assertThat(UUID.fromString(id.value()).version()).isEqualTo(3);
    assertThat(id.value()).isEqualTo(id.value().toLowerCase());
    assertThat(id.keyed()).isTrue();
    assertThat(id.sagaScoped()).isFalse();
    assertThat(id.sagaId()).isNull();
    assertThat(id.stepName()).isNull();
    assertThat(id.ordinal()).isZero();
    assertThat(id.commandType()).isEqualTo(SendReminder.class.getName());
  }

  @Test
  void isDeterministic() {
    assertThat(CommandId.keyed(SendReminder.class, IdempotencyKey.of("a", "b")))
        .isEqualTo(CommandId.keyed(SendReminder.class, IdempotencyKey.of("a", "b")));
  }

  @Test
  void isScopedByCommandType() {
    IdempotencyKey key = IdempotencyKey.of("same");

    assertThat(CommandId.keyed(SendReminder.class, key).value())
        .isNotEqualTo(CommandId.keyed(String.class, key).value());
  }

  @Test
  void partBoundariesMatter() {
    assertThat(CommandId.keyed(SendReminder.class, IdempotencyKey.of("a/b", "c")).value())
        .isNotEqualTo(CommandId.keyed(SendReminder.class, IdempotencyKey.of("a", "b/c")).value());
    assertThat(CommandId.keyed(SendReminder.class, IdempotencyKey.of("ab")).value())
        .isNotEqualTo(CommandId.keyed(SendReminder.class, IdempotencyKey.of("a", "b")).value());
  }

  @Test
  void inStepKeepsTheValueAndAddsTheScope() {
    CommandId keyed = CommandId.keyed(SendReminder.class, IdempotencyKey.of("k"));

    CommandId inStep = keyed.inStep("saga-1", "remind", 2);

    assertThat(inStep.value()).isEqualTo(keyed.value());
    assertThat(inStep.sagaScoped()).isTrue();
    assertThat(inStep.keyed()).isTrue();
    assertThat(inStep.sagaId()).isEqualTo("saga-1");
    assertThat(inStep.stepName()).isEqualTo("remind");
    assertThat(inStep.ordinal()).isEqualTo(2);
    assertThat(inStep.commandType()).isEqualTo(keyed.commandType());
  }

  @Test
  void inStepNeedsAnUnscopedKeyedIdentity() {
    CommandId keyed = CommandId.keyed(SendReminder.class, IdempotencyKey.of("k"));

    assertThatThrownBy(() -> CommandId.unscoped("T").inStep("s", "step", 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not keyed");
    assertThatThrownBy(() -> CommandId.of("s", "step", "T", 1).inStep("s", "step", 1))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> keyed.inStep("s", "step", 1).inStep("s", "step", 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("already saga-scoped");
    assertThatThrownBy(() -> keyed.inStep(" ", "step", 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> keyed.inStep("s", "step", 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void noKeyedValueEqualsASagaPositionValue() {
    // A saga id built to mimic the keyed name still hashes without the 0xFF namespace.
    String type = SendReminder.class.getName();
    CommandId keyed = CommandId.keyed(SendReminder.class, IdempotencyKey.of("k"));
    CommandId mimic = CommandId.of("sagaforge-keyed" + type, "1:k", type, 1);

    assertThat(mimic.value()).isNotEqualTo(keyed.value());
  }

  @Test
  void nullArgumentsAreRejected() {
    assertThatThrownBy(() -> CommandId.keyed(null, IdempotencyKey.of("k")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CommandId.keyed(SendReminder.class, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void canonicalConstructorAcceptsTheFourCombinations() {
    assertThat(new CommandId("s", "step", "T", 1, "v", true, false).keyed()).isFalse();
    assertThat(new CommandId("s", "step", "T", 1, "v", true, true).keyed()).isTrue();
    assertThat(new CommandId(null, null, "T", 0, "v", false, true).keyed()).isTrue();
    assertThat(new CommandId(null, null, "T", 0, "v", false, false).keyed()).isFalse();
  }

  @Test
  void canonicalConstructorRejectsInvalidCombinations() {
    assertThatThrownBy(() -> new CommandId("s", null, "T", 0, "v", false, true))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new CommandId("s", "step", "T", 0, "v", true, true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void sixArgumentConstructorIsNotKeyed() {
    assertThat(new CommandId("s", "step", "T", 1, "v", true).keyed()).isFalse();
    assertThat(CommandId.of("s", "step", "T", 1).keyed()).isFalse();
    assertThat(CommandId.unscoped("T").keyed()).isFalse();
  }
}
