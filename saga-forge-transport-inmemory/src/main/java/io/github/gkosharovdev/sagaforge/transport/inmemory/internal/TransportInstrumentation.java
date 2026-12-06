package io.github.gkosharovdev.sagaforge.transport.inmemory.internal;

import io.github.gkosharovdev.sagaforge.core.failure.ClassificationSource;
import io.github.gkosharovdev.sagaforge.core.failure.ClassifiedFailure;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorRequest;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.core.telemetry.SagaTelemetrySettings;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The in-memory transport's OpenTelemetry instrumentation ({@code specs/010-otel-observability}
 * research §3, §4, contracts/message-context.md): it injects the current trace context into each
 * stored message, continues it in a {@code CONSUMER} span {@code saga_forge.delivery} on delivery,
 * and exposes the message-store gauges. Its own failures are logged once per kind ({@code
 * saga.telemetry.failed}) and never reach a delivery (FR-012).
 *
 * <p>Thread-safe.
 */
public final class TransportInstrumentation {

  static final String SCOPE = "io.github.gkosharovdev.sagaforge";
  static final String DELIVERY = "saga_forge.delivery";

  static final AttributeKey<String> MESSAGING_SYSTEM = AttributeKey.stringKey("messaging.system");
  static final AttributeKey<String> MESSAGING_OPERATION =
      AttributeKey.stringKey("messaging.operation.type");
  static final AttributeKey<String> MESSAGE_ID = AttributeKey.stringKey("messaging.message.id");
  static final AttributeKey<String> MESSAGE_KIND =
      AttributeKey.stringKey("saga_forge.message.kind");
  static final AttributeKey<String> PAYLOAD_TYPE =
      AttributeKey.stringKey("saga_forge.payload.type");
  static final AttributeKey<Long> DELIVERY_ATTEMPT =
      AttributeKey.longKey("saga_forge.delivery.attempt");
  static final AttributeKey<String> NOT_BEFORE =
      AttributeKey.stringKey("saga_forge.message.not_before");
  static final AttributeKey<String> MESSAGE_STATUS =
      AttributeKey.stringKey("saga_forge.message.status");
  static final AttributeKey<String> ERROR_TYPE = AttributeKey.stringKey("error.type");
  static final AttributeKey<String> FAILURE_MESSAGE =
      AttributeKey.stringKey("saga_forge.failure.message");
  static final AttributeKey<String> COMMAND_CLASSIFICATION =
      AttributeKey.stringKey("saga_forge.command.classification");
  static final AttributeKey<Boolean> COMMAND_REPORTED =
      AttributeKey.booleanKey("saga_forge.command.reported");
  static final AttributeKey<String> CLASSIFICATION = AttributeKey.stringKey("classification");
  static final AttributeKey<String> CLASSIFICATION_SOURCE =
      AttributeKey.stringKey("classification.source");
  static final AttributeKey<String> COMMAND_CLASSIFICATION_SOURCE =
      AttributeKey.stringKey("saga_forge.command.classification.source");
  static final AttributeKey<String> COMMAND_DECIDING_TYPE =
      AttributeKey.stringKey("saga_forge.command.deciding_type");
  static final String COMMAND_FAILURES = "saga_forge.command.failures";

  /** Keyed commands not stored because their id was already stored (021). */
  static final String COMMAND_DUPLICATES = "saga_forge.command.duplicates";

  /** Operator writes on messages, by action and result (023). */
  static final String MESSAGE_OPERATIONS = "saga_forge.message.operations";

  static final AttributeKey<String> MESSAGE_ACTION =
      AttributeKey.stringKey("saga_forge.message.action");
  static final AttributeKey<String> MESSAGE_RESULT =
      AttributeKey.stringKey("saga_forge.message.result");

  static final AttributeKey<String> COMMAND_TYPE =
      AttributeKey.stringKey("saga_forge.command.type");

  /** 1 while this relay leads its message store, else 0 (013). */
  static final String RELAY_ACTIVE = "saga_forge.relay.active";

  /** Leadership changes of this relay: acquired, lost, released (013). */
  static final String LEADERSHIP_CHANGES = "saga_forge.relay.leadership_changes";

  static final AttributeKey<String> LEADERSHIP_CHANGE =
      AttributeKey.stringKey("saga_forge.leadership.change");

  private static final TextMapGetter<Map<String, String>> GETTER =
      new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
          return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
          return carrier == null ? null : carrier.get(key);
        }
      };

  private final Tracer tracer;
  private final Meter meter;
  private final TextMapPropagator propagator;
  private final boolean tracing;
  private final SagaTelemetrySettings settings;
  private final Logger logger;
  private final DoubleHistogram deliveryDuration;
  private final LongCounter commandFailures;
  private final LongCounter leadershipChanges;
  private final LongCounter commandDuplicates;
  private final LongCounter messageOperations;
  private final Set<String> failedKinds = ConcurrentHashMap.newKeySet();

  /**
   * @param openTelemetry where spans and metrics go; {@link OpenTelemetry#noop()} records nothing
   * @param settings what is recorded
   * @param logger where instrumentation failures are logged
   */
  public TransportInstrumentation(
      OpenTelemetry openTelemetry, SagaTelemetrySettings settings, Logger logger) {
    this.settings = settings;
    this.logger = logger;
    this.tracing = settings.tracing();
    String version = versionOf(TransportInstrumentation.class);
    this.tracer =
        (settings.tracing() ? openTelemetry.getTracerProvider() : TracerProvider.noop())
            .tracerBuilder(SCOPE)
            .setInstrumentationVersion(version)
            .build();
    this.meter =
        (settings.metrics() ? openTelemetry.getMeterProvider() : MeterProvider.noop())
            .meterBuilder(SCOPE)
            .setInstrumentationVersion(version)
            .build();
    this.propagator = openTelemetry.getPropagators().getTextMapPropagator();
    this.deliveryDuration = meter.histogramBuilder(DELIVERY + ".duration").setUnit("s").build();
    this.commandFailures = meter.counterBuilder(COMMAND_FAILURES).setUnit("{command}").build();
    this.leadershipChanges = meter.counterBuilder(LEADERSHIP_CHANGES).setUnit("{change}").build();
    this.commandDuplicates = meter.counterBuilder(COMMAND_DUPLICATES).setUnit("{command}").build();
    this.messageOperations =
        meter.counterBuilder(MESSAGE_OPERATIONS).setUnit("{operation}").build();
  }

  /**
   * Logs and counts one operator write on a message ({@code specs/023-message-operations}
   * contracts/message-operations-api.md "Side effects of an applied write").
   *
   * @param action {@code redeliver} or {@code discard}
   * @param messageId the message the operator named
   * @param request who asked and why
   * @param result what the store answered
   */
  public void messageOperation(
      String action, String messageId, OperatorRequest request, MessageOperationResult result) {
    String outcome =
        switch (result) {
          case MessageOperationResult.Applied applied -> "applied";
          case MessageOperationResult.NotApplied notApplied ->
              notApplied.reason().name().toLowerCase(Locale.ROOT);
        };
    if (result instanceof MessageOperationResult.Applied applied) {
      StoredMessage message = applied.message();
      boolean sagaScoped = message.commandId() != null && message.commandId().sagaScoped();
      logger.log(
          Level.INFO,
          () ->
              "saga.transport.message."
                  + ("redeliver".equals(action) ? "redelivered" : "discarded")
                  + " message="
                  + message.messageId()
                  + " payloadType="
                  + message.payloadType()
                  + " kind="
                  + message.kind()
                  + " orderingKey="
                  + message.orderingKey()
                  + " operator="
                  + request.operator()
                  + " reason="
                  + request.reason()
                  + (sagaScoped ? " sagaId=" + message.commandId().sagaId() : ""));
    } else {
      logger.log(
          Level.DEBUG,
          () ->
              "saga.transport.message.operation.refused action="
                  + action
                  + " message="
                  + messageId
                  + " result="
                  + outcome);
    }
    try {
      messageOperations.add(1, Attributes.of(MESSAGE_ACTION, action, MESSAGE_RESULT, outcome));
    } catch (RuntimeException failure) {
      failed(MESSAGE_OPERATIONS, failure);
    }
  }

  /** A change of this relay's leadership ({@code specs/013-active-standby-relay} R9). */
  public enum LeadershipChange {
    ACQUIRED,
    LOST,
    RELEASED;

    String attribute() {
      return name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  /** Counts one leadership change of this relay. */
  public void leadershipChanged(LeadershipChange change) {
    try {
      leadershipChanges.add(1, Attributes.of(LEADERSHIP_CHANGE, change.attribute()));
    } catch (RuntimeException failure) {
      failed(LEADERSHIP_CHANGES, failure);
    }
  }

  /**
   * Registers the {@code saga_forge.relay.active} gauge over {@code leading}.
   *
   * @return closes the gauge
   */
  public AutoCloseable relayActiveGauge(java.util.function.BooleanSupplier leading) {
    try {
      return meter
          .gaugeBuilder(RELAY_ACTIVE)
          .ofLongs()
          .setUnit("{relay}")
          .buildWithCallback(measurement -> measurement.record(leading.getAsBoolean() ? 1 : 0));
    } catch (RuntimeException failure) {
      failed(RELAY_ACTIVE, failure);
      return () -> {};
    }
  }

  /**
   * The current trace context as a carrier to store with a message; empty without a recording span.
   */
  public Map<String, String> currentContext() {
    if (!tracing || !Span.current().getSpanContext().isValid()) {
      return Map.of();
    }
    try {
      Map<String, String> carrier = new HashMap<>();
      propagator.inject(Context.current(), carrier, (target, key, value) -> target.put(key, value));
      return carrier;
    } catch (RuntimeException failure) {
      failed("inject", failure);
      return Map.of();
    }
  }

  /**
   * A message appended with a due time ({@code specs/017-saga-deadlines}): on its first attempt
   * (the lease counted it) its next attempt is still the {@code notBefore} it was appended with,
   * later than when it was recorded.
   */
  private static boolean scheduled(StoredMessage message) {
    return message.attempts() <= 1
        && message.nextAttemptAt() != null
        && message.nextAttemptAt().isAfter(message.recordedAt());
  }

  /**
   * Starts the {@code CONSUMER} delivery span of {@code message}, parented by its stored context,
   * and makes it current.
   */
  public Delivery startDelivery(StoredMessage message) {
    long started = System.nanoTime();
    Attributes metricAttributes =
        Attributes.of(
            MESSAGING_SYSTEM,
            "saga_forge.inmemory",
            MESSAGE_KIND,
            message.kind().name().toLowerCase(java.util.Locale.ROOT),
            PAYLOAD_TYPE,
            message.payloadType());
    try {
      Context parent =
          message.traceContext().isEmpty()
              ? Context.root()
              : propagator.extract(Context.root(), message.traceContext(), GETTER);
      Span span =
          tracer
              .spanBuilder(DELIVERY)
              .setSpanKind(SpanKind.CONSUMER)
              .setParent(parent)
              .setAllAttributes(metricAttributes)
              .setAttribute(MESSAGING_OPERATION, "process")
              .setAttribute(MESSAGE_ID, message.messageId())
              .setAttribute(DELIVERY_ATTEMPT, (long) message.attempts())
              .startSpan();
      if (scheduled(message)) {
        span.setAttribute(NOT_BEFORE, message.nextAttemptAt().toString());
      }
      return new Delivery(span, span.makeCurrent(), started, metricAttributes);
    } catch (RuntimeException failure) {
      failed(DELIVERY, failure);
      return new Delivery(Span.getInvalid(), Scope.noop(), started, metricAttributes);
    }
  }

  /**
   * Registers the message-store gauges ({@code saga_forge.message_store.messages} per status and
   * {@code saga_forge.message_store.oldest_unconsumed.age}), reading {@code status} at most once
   * per {@code refresh}.
   *
   * @return closes the gauges
   */
  public AutoCloseable gauges(Supplier<BacklogStatus> status, Duration refresh, Clock clock) {
    try {
      CachedStatus cached = new CachedStatus(status, refresh, clock);
      AutoCloseable messages =
          meter
              .gaugeBuilder("saga_forge.message_store.messages")
              .setUnit("{message}")
              .buildWithCallback(
                  measurement ->
                      cached
                          .get()
                          .counts()
                          .forEach(
                              (messageStatus, count) ->
                                  measurement.record(
                                      count, Attributes.of(MESSAGE_STATUS, messageStatus.name()))));
      AutoCloseable age =
          meter
              .gaugeBuilder("saga_forge.message_store.oldest_unconsumed.age")
              .setUnit("s")
              .buildWithCallback(
                  measurement ->
                      measurement.record(
                          cached
                              .get()
                              .oldestUnconsumed()
                              .map(duration -> duration.toMillis() / 1_000.0)
                              .orElse(0.0)));
      return () -> {
        messages.close();
        age.close();
      };
    } catch (RuntimeException failure) {
      failed("gauges", failure);
      return () -> {};
    }
  }

  /**
   * Counts one keyed command that was not stored because a message with its id is retained ({@code
   * specs/021-sender-command-identity} contracts/gateway-and-identity.md "Observability").
   *
   * @param commandType the command's class name
   */
  public void commandDuplicate(String commandType) {
    try {
      commandDuplicates.add(1, Attributes.of(COMMAND_TYPE, commandType));
    } catch (RuntimeException failure) {
      failed(COMMAND_DUPLICATES, failure);
    }
  }

  /**
   * Counts one failed outbox command reported to its saga ({@code
   * specs/012-outbox-command-failure-feedback} contracts/relay-classification.md "Telemetry").
   *
   * @param classification {@code FINAL} or {@code EXHAUSTED}
   */
  public void commandReported(FailureClassification classification) {
    commandReported(classification, ClassificationSource.NONE);
  }

  /** Counts a reported command failure with what decided its classification (022). */
  public void commandReported(FailureClassification classification, ClassificationSource source) {
    try {
      commandFailures.add(
          1,
          Attributes.of(
              CLASSIFICATION,
              lowerCase(classification),
              CLASSIFICATION_SOURCE,
              source.name().toLowerCase(java.util.Locale.ROOT)));
    } catch (RuntimeException failure) {
      failed(COMMAND_FAILURES, failure);
    }
  }

  private static String lowerCase(FailureClassification classification) {
    return classification.name().toLowerCase(java.util.Locale.ROOT);
  }

  private void failed(String kind, RuntimeException failure) {
    if (failedKinds.add(kind)) {
      logger.log(
          Level.WARNING, "saga.telemetry.failed kind=" + kind + " cause=" + failure, failure);
    }
  }

  private static String versionOf(Class<?> type) {
    String version =
        type.getPackage() == null ? null : type.getPackage().getImplementationVersion();
    return version == null ? "unknown" : version;
  }

  /** The figures the gauges report: counts per status and the oldest unconsumed message's age. */
  public record BacklogStatus(
      Map<MessageStatus, Integer> counts, java.util.Optional<Duration> oldestUnconsumed) {}

  /** One delivery span, current until {@link #close()}. */
  public final class Delivery implements AutoCloseable {

    private final Span span;
    private final Scope scope;
    private final long started;
    private final Attributes metricAttributes;
    private String errorType;

    private Delivery(Span span, Scope scope, long started, Attributes metricAttributes) {
      this.span = span;
      this.scope = scope;
      this.started = started;
      this.metricAttributes = metricAttributes;
    }

    /** Marks the delivery failed. */
    public void fail(Throwable failure) {
      try {
        errorType = failure.getClass().getName();
        span.setAttribute(ERROR_TYPE, errorType);
        span.setStatus(StatusCode.ERROR);
        if (settings.recordFailureMessages()) {
          span.setAttribute(FAILURE_MESSAGE, String.valueOf(failure.getMessage()));
          span.recordException(failure);
        }
      } catch (RuntimeException broken) {
        failed(DELIVERY, broken);
      }
    }

    /**
     * Records how a failed command's failure was classified: {@code final}, {@code transient} or
     * {@code unclassified}.
     */
    public void classified(FailureClassification classification) {
      try {
        span.setAttribute(COMMAND_CLASSIFICATION, lowerCase(classification));
      } catch (RuntimeException broken) {
        failed(DELIVERY, broken);
      }
    }

    /** Records the classification, what decided it and the deciding type, if any (022). */
    public void classified(ClassifiedFailure classified) {
      classified(classified.classification());
      try {
        span.setAttribute(
            COMMAND_CLASSIFICATION_SOURCE,
            classified.source().name().toLowerCase(java.util.Locale.ROOT));
        if (classified.causes().decidingType() != null) {
          span.setAttribute(COMMAND_DECIDING_TYPE, classified.causes().decidingType());
        }
      } catch (RuntimeException broken) {
        failed(DELIVERY, broken);
      }
    }

    /**
     * Records that the failed command was reported to its saga as {@code classification}, and
     * counts it.
     */
    public void reported(FailureClassification classification) {
      reported(classification, ClassificationSource.NONE);
    }

    /** As {@link #reported(FailureClassification)}, counting what decided it (022). */
    public void reported(FailureClassification classification, ClassificationSource source) {
      try {
        span.setAttribute(COMMAND_REPORTED, true);
      } catch (RuntimeException broken) {
        failed(DELIVERY, broken);
      }
      commandReported(classification, source);
    }

    @Override
    public void close() {
      try {
        scope.close();
        Attributes recorded =
            errorType == null
                ? metricAttributes
                : metricAttributes.toBuilder().put(ERROR_TYPE, errorType).build();
        deliveryDuration.record((System.nanoTime() - started) / 1_000_000_000.0, recorded);
        span.end();
      } catch (RuntimeException failure) {
        failed(DELIVERY, failure);
      }
    }
  }

  /** Reads the status at most once per {@code refresh}. */
  private static final class CachedStatus {

    private final Supplier<BacklogStatus> source;
    private final Duration refresh;
    private final Clock clock;
    private Instant readAt;
    private BacklogStatus value;

    CachedStatus(Supplier<BacklogStatus> source, Duration refresh, Clock clock) {
      this.source = source;
      this.refresh = refresh;
      this.clock = clock;
    }

    synchronized BacklogStatus get() {
      Instant now = clock.instant();
      if (value == null || !now.isBefore(readAt.plus(refresh))) {
        try {
          value = source.get();
        } catch (RuntimeException failure) {
          value = value != null ? value : new BacklogStatus(Map.of(), java.util.Optional.empty());
        }
        readAt = now;
      }
      return value;
    }
  }
}
