package io.github.gkosharovdev.sagaforge.core.failure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link FailureCauses} (022 contracts/failure-classification.md C6). */
class FailureCausesTest {

  static final class Looping extends RuntimeException {
    private Throwable next;

    @Override
    public synchronized Throwable getCause() {
      return next;
    }
  }

  @Test
  @DisplayName("the chain is recorded outermost first, with the deciding type")
  void chainOrder() {
    IllegalStateException failure =
        new IllegalStateException("outer", new IllegalArgumentException("inner"));

    FailureCauses causes = FailureCauses.of(failure, IllegalArgumentException.class);

    assertThat(causes.types())
        .containsExactly(
            IllegalStateException.class.getName(), IllegalArgumentException.class.getName());
    assertThat(causes.truncated()).isFalse();
    assertThat(causes.decidingType()).isEqualTo(IllegalArgumentException.class.getName());
    assertThat(causes.outermost()).isEqualTo(IllegalStateException.class.getName());
  }

  @Test
  @DisplayName("a chain longer than the bound is cut and marked truncated")
  void bound() {
    Throwable failure = new RuntimeException("0");
    for (int i = 1; i < 20; i++) {
      failure = new IllegalStateException(String.valueOf(i), failure);
    }

    FailureCauses causes = FailureCauses.of(failure, null);

    assertThat(causes.types()).hasSize(FailureCauses.MAX_TYPES);
    assertThat(causes.truncated()).isTrue();
  }

  @Test
  @DisplayName("a cycle stops the walk and is marked truncated")
  void cycle() {
    Looping first = new Looping();
    Looping second = new Looping();
    first.next = second;
    second.next = first;

    FailureCauses causes = FailureCauses.of(first, null);

    assertThat(causes.types()).hasSize(2);
    assertThat(causes.truncated()).isTrue();
  }

  @Test
  @DisplayName("a deciding type outside a complete chain is rejected")
  void decidingTypeMustBeInChain() {
    assertThatThrownBy(
            () -> FailureCauses.of(new IllegalStateException(), IllegalArgumentException.class))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("decidingType");
  }

  @Test
  @DisplayName("unknown(type) is a one-entry chain without a decider")
  void unknown() {
    FailureCauses causes = FailureCauses.unknown("a.B");

    assertThat(causes.types()).containsExactly("a.B");
    assertThat(causes.truncated()).isFalse();
    assertThat(causes.decidingType()).isNull();
  }

  @Test
  @DisplayName("invalid components are rejected and the list is copied")
  void validation() {
    List<String> types = new ArrayList<>(List.of("a.B"));
    FailureCauses causes = new FailureCauses(types, false, null);
    types.add("c.D");

    assertThat(causes.types()).containsExactly("a.B");
    assertThatThrownBy(() -> new FailureCauses(List.of(), false, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FailureCauses(List.of(" "), false, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FailureCauses.of(null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FailureCauses.unknown(""))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
