package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.execution.harness.RecordingEventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaObjectProvider;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.retry.RecordingPause;
import io.github.gkosharovdev.sagaforge.runtime.support.CapturingOutbox;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.RecordingLogger;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

/**
 * A runtime over {@link ReopenSaga} with in-memory stores, a recording retry pause and a capturing
 * outbox ({@code specs/025-additional-associations} T010).
 */
public final class ReopenFixture {

  public static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private final ReopenScript script = new ReopenScript();
  private final ReopenService service = new ReopenService();
  private final RecordingPause pause = new RecordingPause();
  private final InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
  private final TransactionalInMemoryStorageProvider storage =
      new TransactionalInMemoryStorageProvider(boundary);
  private final InMemorySagaContextStore contexts = new InMemorySagaContextStore();
  private final RecordingLogger logger = new RecordingLogger();
  private final CapturingOutbox outbox = CapturingOutbox.afterCommit();
  private final AtomicInteger sagaIds = new AtomicInteger();
  private SagaRuntime runtime;

  public ReopenFixture() {
    runtime = build(storage);
  }

  /** Replaces the runtime with one whose storage calls go through {@code over}. */
  public ReopenFixture withStorage(UnaryOperator<StorageProvider> over) {
    runtime = build(over.apply(storage));
    return this;
  }

  private SagaRuntime build(StorageProvider over) {
    SagaRuntime built =
        SagaRuntime.builder()
            .register(ReopenSaga.class, ReopenService.class, Booking.class)
            .storage(over)
            .contextStore(contexts)
            .transactions(boundary)
            .dispatcher(new RecordingEventDispatcher())
            .outbox(outbox)
            .handlerInstances(new MapHandlerInstanceProvider().register(service))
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
            .retryPause(pause)
            .clock(Clock.fixed(NOW, ZoneOffset.UTC))
            .sagaIds(() -> "saga-" + sagaIds.incrementAndGet())
            .logger(logger)
            .build();
    built.start();
    return built;
  }

  public SagaHandlingResult request(String bookingId, String changeRequestId) {
    return only(runtime.receive(new ReopenRequested(bookingId, changeRequestId)));
  }

  public HandlingReport done(String bookingId, String changeRequestId) {
    return runtime.receive(new ReopenDone(bookingId, changeRequestId));
  }

  public HandlingReport rejected(String bookingId, String changeRequestId) {
    return runtime.receive(new ReopenRejected(bookingId, changeRequestId));
  }

  public HandlingReport claimReleased(String bookingId, String claimId) {
    return runtime.receive(new ClaimReleased(bookingId, claimId));
  }

  public static SagaHandlingResult only(HandlingReport report) {
    if (report.results().size() != 1) {
      throw new IllegalStateException("Expected one result, got " + report.results());
    }
    return report.results().get(0);
  }

  public SagaInstance committed(String sagaId) {
    return storage.committed().findById(sagaId).orElseThrow();
  }

  public SagaRuntime runtime() {
    return runtime;
  }

  public ReopenScript script() {
    return script;
  }

  public ReopenService service() {
    return service;
  }

  public RecordingPause pause() {
    return pause;
  }

  public TransactionalInMemoryStorageProvider storage() {
    return storage;
  }

  public RecordingLogger logger() {
    return logger;
  }

  public CapturingOutbox outbox() {
    return outbox;
  }

  public List<String> addedLogged() {
    return logger.byEvent("saga.association.added").stream()
        .map(logged -> logged.keys().get("property") + "=" + logged.keys().get("value"))
        .toList();
  }
}
