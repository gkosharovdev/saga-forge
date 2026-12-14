package io.github.gkosharovdev.sagaforge.storage.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.execution.harness.RecordingEventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaObjectProvider;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.Booking;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ClaimReleased;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenDone;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenRequested;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenSaga;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenScript;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenService;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Additional associations over Postgres: contract rule C11 ({@code
 * specs/025-additional-associations} T024). Several associations round-trip in {@code
 * saga_association}, each finds the instance, and an instance stored with one association, as 0.9.x
 * wrote it, continues and adds another.
 */
@Tag("container")
class AssociationsPostgresContainerTest {

  private final DataSource dataSource = PostgresTestSupport.newDataSource();
  private final JdbcTransactionBoundary boundary = new JdbcTransactionBoundary(dataSource);
  private final PostgresStorageProvider storage = new PostgresStorageProvider(dataSource, boundary);
  private SagaRuntime runtime;

  @BeforeEach
  void start() {
    PostgresTestSupport.reset();
    ReopenScript script = new ReopenScript();
    runtime =
        SagaRuntime.builder()
            .register(ReopenSaga.class, ReopenService.class, Booking.class)
            .storage(storage)
            .contextStore(new PostgresSagaContextStore(dataSource))
            .transactions(boundary)
            .dispatcher(new RecordingEventDispatcher())
            .handlerInstances(new MapHandlerInstanceProvider().register(new ReopenService()))
            .sagaObjects(
                new SagaObjectProvider() {
                  @Override
                  public boolean supports(Class<?> sagaType) {
                    return sagaType == ReopenSaga.class;
                  }

                  @Override
                  public Object newInstance(Class<?> sagaType) {
                    return new ReopenSaga(script);
                  }
                })
            .build();
    runtime.start();
  }

  private static SagaHandlingResult only(HandlingReport report) {
    assertThat(report.results()).hasSize(1);
    return report.results().get(0);
  }

  @Test
  @DisplayName("several associations round-trip, each finds the instance, and a later one adds")
  void roundTrip() {
    String sagaId = only(runtime.receive(new ReopenRequested("b-1", "r-1"))).sagaId();

    assertThat(storage.findById(sagaId).orElseThrow().associations())
        .containsExactlyInAnyOrderEntriesOf(Map.of("bookingId", "b-1", "changeRequestId", "r-1"));
    assertThat(storage.findByAssociation("bookingId", "b-1"))
        .extracting(SagaInstance::sagaId)
        .containsExactly(sagaId);
    assertThat(storage.findByAssociation("changeRequestId", "r-1"))
        .extracting(SagaInstance::sagaId)
        .containsExactly(sagaId);

    only(runtime.receive(new ClaimReleased("b-1", "c-1")));

    assertThat(storage.findById(sagaId).orElseThrow().associations())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("bookingId", "b-1", "changeRequestId", "r-1", "claimId", "c-1"));

    SagaHandlingResult done = only(runtime.receive(new ReopenDone("b-1", "r-1")));
    assertThat(done.sagaId()).isEqualTo(sagaId);
    assertThat(done.outcome()).isEqualTo(HandlingOutcome.COMPLETED);
  }

  @Test
  @DisplayName(
      "an instance stored with one association, as 0.9.x wrote it, continues and adds another")
  void upgradedInstance() {
    String sagaId = only(runtime.receive(new ReopenRequested("b-9", "r-9"))).sagaId();
    // As 0.9.x stored it: the start association only.
    PostgresTestSupport.execute(
        dataSource, "DELETE FROM saga_association WHERE association_property = 'changeRequestId'");
    assertThat(storage.findById(sagaId).orElseThrow().associations())
        .containsExactlyEntriesOf(Map.of("bookingId", "b-9"));

    SagaHandlingResult claim = only(runtime.receive(new ClaimReleased("b-9", "c-9")));

    assertThat(claim.sagaId()).isEqualTo(sagaId);
    assertThat(claim.outcome()).isEqualTo(HandlingOutcome.WAITING);
    assertThat(storage.findById(sagaId).orElseThrow().associations())
        .containsExactlyInAnyOrderEntriesOf(Map.of("bookingId", "b-9", "claimId", "c-9"));
    assertThat(storage.findByAssociation("claimId", "c-9"))
        .extracting(SagaInstance::sagaId)
        .containsExactly(sagaId);
  }
}
