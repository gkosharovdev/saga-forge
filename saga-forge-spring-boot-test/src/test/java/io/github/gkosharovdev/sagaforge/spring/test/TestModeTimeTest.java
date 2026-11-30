package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.operations.RecoveryReport;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.spring.test.app.deadline.DeadlineTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.deadline.DeadlineTestApp.DepositSaga;
import io.github.gkosharovdev.sagaforge.spring.test.app.deadline.DeadlineTestApp.Deposits;
import io.github.gkosharovdev.sagaforge.spring.test.app.deadline.DeadlineTestApp.Reminders;
import io.github.gkosharovdev.sagaforge.spring.test.app.deadline.DeadlineTestApp.RentalDesk;
import io.github.gkosharovdev.sagaforge.spring.test.app.deadline.DeadlineTestApp.RentalSaga;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * {@code specs/020-spring-context-tests} T031, T032 (FR-014, FR-015, SC-004): deadlines, retries,
 * scheduled commands and recovery on the test clock, each case well under a second of real time.
 * The attached fixture's {@code whenTimeElapses} delivers what is due through the same loop-back
 * transport the context's synchronous delivery drains, so it needs no hook of its own (T031).
 */
class TestModeTimeTest {

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;
  private static RentalDesk desk;
  private long begin;

  @BeforeAll
  static void start() {
    context = TestApps.run(DeadlineTestApp.class);
    sagas = SagaForgeTestMode.fixture(context);
    desk = context.getBean(RentalDesk.class);
  }

  @AfterAll
  static void stop() {
    context.close();
  }

  @BeforeEach
  void reset() {
    sagas.reset();
    begin = System.nanoTime();
  }

  @AfterEach
  void fast() {
    assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(1));
  }

  @Test
  @DisplayName("one hour later the timeout step has run")
  void deadlineExpires() {
    desk.rent("r-1");

    sagas
        .whenTimeElapses(Duration.ofHours(1))
        .instance(RentalSaga.class, "r-1")
        .expectDeadlineExpired("window")
        .expectCompletedStep("overdue")
        .expectStatus(SagaStatus.COMPLETED);
  }

  @Test
  @DisplayName("59 minutes later the deadline is still open")
  void deadlineStillOpen() {
    desk.rent("r-2");

    sagas
        .whenTimeElapses(Duration.ofMinutes(59))
        .instance(RentalSaga.class, "r-2")
        .expectOpenDeadline("window")
        .expectStatus(SagaStatus.RUNNING);
  }

  @Test
  @DisplayName("a step retried on the test clock completes on attempt 3")
  void retriedOnTheClock() {
    context.getBean(Deposits.class).busyFor(2);

    sagas
        .whenInvoking(() -> desk.requestDeposit("r-3"))
        .instance(DepositSaga.class, "r-3")
        .expectAttempts("requested", 3)
        .expectStatus(SagaStatus.COMPLETED);
    assertThat(context.getBean(Deposits.class).attempts()).isEqualTo(3);
  }

  @Test
  @DisplayName("a command scheduled an hour ahead is handled at one hour, not before")
  void scheduledCommand() {
    Reminders reminders = context.getBean(Reminders.class);
    int before = reminders.sent().size();
    desk.remindInAnHour("r-4");

    sagas.whenTimeElapses(Duration.ofMinutes(59));
    assertThat(reminders.sent()).hasSize(before);

    sagas.whenTimeElapses(Duration.ofMinutes(1));
    assertThat(reminders.sent().subList(before, reminders.sent().size())).containsExactly("r-4");
  }

  @Test
  @DisplayName("no recovery sweep runs on a timer; operations().recover() still works")
  void recovery() {
    desk.rent("r-5");

    sagas.whenTimeElapses(Duration.ofMinutes(30));
    RecoveryReport report = sagas.operations().recover();

    assertThat(report).isNotNull();
    assertThat(sagas.instance(RentalSaga.class, "r-5").status()).isEqualTo(SagaStatus.RUNNING);
  }
}
