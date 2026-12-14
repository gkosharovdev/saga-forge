package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.spring.test.app.reopen.ReopenTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.reopen.ReopenTestApp.Bookings;
import io.github.gkosharovdev.sagaforge.spring.test.app.reopen.ReopenTestApp.ReopenDone;
import io.github.gkosharovdev.sagaforge.spring.test.app.reopen.ReopenTestApp.ReopenRejected;
import io.github.gkosharovdev.sagaforge.spring.test.app.reopen.ReopenTestApp.ReopenRequested;
import io.github.gkosharovdev.sagaforge.spring.test.app.reopen.ReopenTestApp.ReopenSaga;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * {@code specs/025-additional-associations} T023: in a Spring context test, events published by the
 * application route on an association a step added, and a stale one leaves the running instance
 * alone.
 */
class TestModeAssociationsTest {

  @Test
  @DisplayName("an added association routes; a stale event touches only the ended instance")
  void addedAssociationRoutes() {
    try (ConfigurableApplicationContext context = TestApps.run(ReopenTestApp.class)) {
      SagaFixture sagas = SagaForgeTestMode.fixture(context);
      Bookings bookings = context.getBean(Bookings.class);

      bookings.publish(new ReopenRequested("b-1", "A"));
      bookings.publish(new ReopenDone("b-1", "A"));
      bookings.publish(new ReopenRequested("b-1", "B"));
      bookings.publish(new ReopenRejected("b-1", "A"));

      assertThat(sagas.instance(ReopenSaga.class, "A").status()).isEqualTo(SagaStatus.COMPLETED);
      assertThat(sagas.instance(ReopenSaga.class, "B").status()).isEqualTo(SagaStatus.RUNNING);
      assertThat(sagas.instance(ReopenSaga.class, "B").associations())
          .containsEntry("bookingId", "b-1")
          .containsEntry("changeRequestId", "B");
    }
  }
}
