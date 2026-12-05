package io.github.gkosharovdev.sagaforge.core.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code IdempotencyKey} validation (specs/021-sender-command-identity, research R1). */
class IdempotencyKeyTest {

  @Test
  void onePart() {
    IdempotencyKey key = IdempotencyKey.of("request-42");

    assertThat(key.parts()).containsExactly("request-42");
    assertThat(key).isEqualTo(IdempotencyKey.of("request-42"));
  }

  @Test
  void twoPartsAreNotTheJoinedPart() {
    IdempotencyKey two = IdempotencyKey.of("booking-7", "2027-01-10");

    assertThat(two.parts()).containsExactly("booking-7", "2027-01-10");
    assertThat(two).isNotEqualTo(IdempotencyKey.of("booking-7/2027-01-10"));
    assertThat(two).isNotEqualTo(IdempotencyKey.of("2027-01-10", "booking-7"));
  }

  @Test
  void blankNullAndEmptyPartsAreRejected() {
    assertThatThrownBy(() -> IdempotencyKey.of(""))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("part 1");
    assertThatThrownBy(() -> IdempotencyKey.of(" "))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("part 1");
    assertThatThrownBy(() -> IdempotencyKey.of("a", (String) null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("part 2");
    assertThatThrownBy(() -> new IdempotencyKey(List.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at least one part");
    assertThatThrownBy(() -> new IdempotencyKey(null)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void tooManyPartsAreRejected() {
    List<String> seventeen = Collections.nCopies(17, "x");

    assertThat(new IdempotencyKey(Collections.nCopies(16, "x")).parts()).hasSize(16);
    assertThatThrownBy(() -> new IdempotencyKey(seventeen))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at most 16 parts");
  }

  @Test
  void tooLongPartIsRejected() {
    assertThat(IdempotencyKey.of("x".repeat(1_024)).parts().get(0)).hasSize(1_024);
    assertThatThrownBy(() -> IdempotencyKey.of("ok", "x".repeat(1_025)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("part 2")
        .hasMessageContaining("1025");
  }

  @Test
  void copiesAMutableList() {
    List<String> parts = new ArrayList<>(List.of("a", "b"));
    IdempotencyKey key = new IdempotencyKey(parts);

    parts.add("c");

    assertThat(key.parts()).containsExactly("a", "b");
    assertThatThrownBy(() -> key.parts().add("d"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void toStringJoinsWithSlash() {
    assertThat(IdempotencyKey.of("booking-7", "2027-01-10")).hasToString("booking-7/2027-01-10");
  }
}
