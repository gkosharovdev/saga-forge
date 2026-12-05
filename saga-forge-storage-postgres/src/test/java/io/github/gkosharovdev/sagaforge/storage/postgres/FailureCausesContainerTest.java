package io.github.gkosharovdev.sagaforge.storage.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.compensation.CompensationTrigger;
import io.github.gkosharovdev.sagaforge.core.failure.FailureCauses;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.PendingRetry;
import io.github.gkosharovdev.sagaforge.core.spi.SagaFailure;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaLifecycleEntry;
import io.github.gkosharovdev.sagaforge.core.spi.SagaLifecycleEventKind;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.StepCompensation;
import io.github.gkosharovdev.sagaforge.core.spi.StepRecord;
import io.github.gkosharovdev.sagaforge.core.spi.StepStatus;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The cause chain of a recorded failure round-trips through Postgres
 * (specs/022-outbox-failure-policy data-model.md "Storage: Postgres", contract F6): the {@code
 * failure_causes} columns of instances and history entries, and the {@code causes} object inside a
 * pending retry and a compensation trigger. Rows written before V7 read back as the cause type
 * alone.
 */
@Tag("container")
class FailureCausesContainerTest {

  private static final String SAGA_TYPE = "com.example.BookingSaga";
  private static final Instant AT =
      Instant.parse("2026-12-05T10:00:00.123456Z").truncatedTo(ChronoUnit.MICROS);
  private static final String OUTER = "java.lang.IllegalStateException";
  private static final String INNER = "com.example.SeatTaken";
  private static final FailureCauses CHAIN = new FailureCauses(List.of(OUTER, INNER), false, INNER);

  private PostgresStorageProvider provider;

  @BeforeEach
  void resetDatabase() {
    PostgresTestSupport.reset();
    provider = new PostgresStorageProvider(PostgresTestSupport.newDataSource());
  }

  private static SagaFailure failure(FailureClassification classification, int attempts) {
    return new SagaFailure("reserve", OUTER, "wrapped", AT, classification, attempts, CHAIN);
  }

  private static SagaInstance instance(
      String sagaId, SagaStatus status, Map<String, StepRecord> steps, SagaFailure failure) {
    return new SagaInstance(
        sagaId,
        SAGA_TYPE,
        Map.of(),
        Map.of("bookingId", sagaId),
        status,
        AT,
        AT,
        steps,
        null,
        failure);
  }

  private static SagaLifecycleEntry entry(
      String sagaId, SagaLifecycleEventKind kind, SagaFailure failure) {
    return new SagaLifecycleEntry(sagaId, kind, null, List.of(), null, failure, AT);
  }

  @Test
  @DisplayName("a FAILED instance and its history entry keep the chain and the deciding type")
  void failedInstanceAndHistory() {
    SagaFailure failed = failure(FailureClassification.FINAL, 1);

    provider.save(
        instance("s-1", SagaStatus.FAILED, Map.of("reserve", StepRecord.notRun()), failed),
        List.of(
            entry("s-1", SagaLifecycleEventKind.CREATED, null),
            entry("s-1", SagaLifecycleEventKind.FAILED, failed)));

    assertThat(provider.findById("s-1").orElseThrow().failure().causes()).isEqualTo(CHAIN);
    assertThat(provider.history("s-1"))
        .filteredOn(e -> e.kind() == SagaLifecycleEventKind.FAILED)
        .singleElement()
        .satisfies(e -> assertThat(e.failure().causes()).isEqualTo(CHAIN));
    assertThat(provider.history("s-1"))
        .filteredOn(e -> e.kind() == SagaLifecycleEventKind.CREATED)
        .singleElement()
        .satisfies(e -> assertThat(e.failure()).isNull());
  }

  @Test
  @DisplayName("a pending retry's last failure keeps its chain")
  void pendingRetry() {
    SagaInstance running =
        instance("s-2", SagaStatus.RUNNING, Map.of("reserve", StepRecord.notRun()), null)
            .withPendingRetry(
                new PendingRetry("reserve", 2, failure(FailureClassification.TRANSIENT, 1)));

    provider.save(running, List.of(entry("s-2", SagaLifecycleEventKind.CREATED, null)));

    assertThat(provider.findById("s-2").orElseThrow().pendingRetry().lastFailure().causes())
        .isEqualTo(CHAIN);
  }

  @Test
  @DisplayName("a compensation trigger's failure keeps its chain, on the instance and the entry")
  void compensationTrigger() {
    CompensationTrigger trigger =
        CompensationTrigger.failed(failure(FailureClassification.FINAL, 1), AT);
    StepRecord done = new StepRecord(StepStatus.COMPLETED, List.of(), 1, List.of(), 1, null);
    SagaInstance compensating =
        new SagaInstance(
            "s-3",
            SAGA_TYPE,
            Map.of(),
            Map.of("bookingId", "s-3"),
            SagaStatus.COMPENSATING,
            AT,
            AT,
            Map.of("reserve", done.withCompensation(StepCompensation.notAttempted())),
            null,
            null,
            null,
            trigger);

    provider.save(
        compensating,
        List.of(
            entry("s-3", SagaLifecycleEventKind.CREATED, null),
            new SagaLifecycleEntry(
                "s-3",
                SagaLifecycleEventKind.COMPENSATION_STARTED,
                null,
                List.of(),
                null,
                null,
                AT,
                trigger)));

    assertThat(provider.findById("s-3").orElseThrow().compensationTrigger().failure().causes())
        .isEqualTo(CHAIN);
    assertThat(provider.history("s-3"))
        .filteredOn(e -> e.kind() == SagaLifecycleEventKind.COMPENSATION_STARTED)
        .singleElement()
        .satisfies(e -> assertThat(e.trigger().failure().causes()).isEqualTo(CHAIN));
  }

  @Test
  @DisplayName("rows written before V7 read back as the cause type alone")
  void rowsBeforeV7() {
    SagaFailure failed = failure(FailureClassification.FINAL, 1);
    provider.save(
        instance("s-4", SagaStatus.FAILED, Map.of("reserve", StepRecord.notRun()), failed),
        List.of(entry("s-4", SagaLifecycleEventKind.FAILED, failed)));
    PostgresTestSupport.execute(
        PostgresTestSupport.newDataSource(),
        "UPDATE saga_instance SET failure_causes = NULL WHERE saga_id = 's-4'");
    PostgresTestSupport.execute(
        PostgresTestSupport.newDataSource(),
        "UPDATE saga_lifecycle_history SET failure_causes = NULL WHERE saga_id = 's-4'");

    assertThat(provider.findById("s-4").orElseThrow().failure().causes())
        .isEqualTo(FailureCauses.unknown(OUTER));
    assertThat(provider.history("s-4").get(0).failure().causes())
        .isEqualTo(FailureCauses.unknown(OUTER));
  }
}
