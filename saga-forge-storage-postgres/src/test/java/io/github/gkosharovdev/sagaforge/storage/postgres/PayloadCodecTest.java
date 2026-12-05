package io.github.gkosharovdev.sagaforge.storage.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import org.junit.jupiter.api.Test;

/** The stored {@code CommandId} JSON (specs/021-sender-command-identity T016). */
class PayloadCodecTest {

  @Test
  void keyedUnscopedRoundTrips() {
    CommandId id = CommandId.keyed(String.class, IdempotencyKey.of("request-42"));

    assertThat(PayloadCodec.decodeCommandId(PayloadCodec.encodeCommandId(id))).isEqualTo(id);
  }

  @Test
  void keyedInStepRoundTrips() {
    CommandId id =
        CommandId.keyed(String.class, IdempotencyKey.of("a", "b")).inStep("saga-1", "step", 2);

    CommandId decoded = PayloadCodec.decodeCommandId(PayloadCodec.encodeCommandId(id));

    assertThat(decoded).isEqualTo(id);
    assertThat(decoded.keyed()).isTrue();
    assertThat(decoded.sagaScoped()).isTrue();
  }

  @Test
  void unkeyedJsonIsUnchanged() {
    CommandId id = CommandId.of("saga-1", "step", "x.Cmd", 1);

    assertThat(PayloadCodec.encodeCommandId(id)).doesNotContain("keyed");
  }

  @Test
  void jsonWrittenBefore021DecodesAsUnkeyed() {
    String old =
        "{\"sagaId\":null,\"stepName\":null,\"commandType\":\"x.Cmd\",\"ordinal\":0,"
            + "\"value\":\"0b4bd5d8-0000-4000-8000-000000000000\",\"sagaScoped\":false}";

    CommandId decoded = PayloadCodec.decodeCommandId(old);

    assertThat(decoded.keyed()).isFalse();
    assertThat(decoded.sagaScoped()).isFalse();
    assertThat(decoded.value()).isEqualTo("0b4bd5d8-0000-4000-8000-000000000000");
  }
}
