package io.github.gkosharovdev.sagaforge.runtime.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.failure.FailureCauses;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelFixture;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelSaga;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ShipParcel;
import io.github.gkosharovdev.sagaforge.runtime.support.TelemetryAssertions;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A delivered {@link CommandFailed} is handed to no saga (022 contracts F3). */
class CommandFailedRoutingTest {

  private final TelemetryAssertions telemetry = new TelemetryAssertions();

  @Test
  @DisplayName("F3: a CommandFailed gives an empty report, no error and no event.ignored span")
  void handedToNoSaga() {
    ParcelFixture fixture = new ParcelFixture(telemetry.openTelemetry());
    CommandId id = CommandId.unscoped(ShipParcel.class.getName());
    CommandFailed event =
        CommandFailed.of(
            new CommandFailure(
                id,
                FailureClassification.EXHAUSTED,
                "com.example.Down",
                3,
                FailureCauses.unknown("com.example.Down")),
            Instant.parse("2026-12-05T10:00:00Z"));

    HandlingReport report = fixture.engine().receive(event);

    assertThat(report.event()).isSameAs(event);
    assertThat(report.results()).isEmpty();
    assertThat(ParcelSaga.ran()).isEmpty();
    assertThat(telemetry.named("saga_forge.event.ignored")).isEmpty();
  }
}
