package io.github.gkosharovdev.sagaforge.spring;

import io.github.gkosharovdev.sagaforge.core.telemetry.SagaTelemetrySettings;
import io.github.gkosharovdev.sagaforge.runtime.AbandonedStartPolicy;
import io.github.gkosharovdev.sagaforge.runtime.RecoverySettings;
import io.github.gkosharovdev.sagaforge.spring.events.ApplicationEventsMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Saga Forge's Spring Boot properties, {@code saga-forge.*} ({@code specs/008-spring-boot-starter}
 * data-model.md). The in-memory transport's tuning lives under {@code saga-forge.transport.*}
 * (007's {@code TransportProperties}).
 */
@ConfigurationProperties("saga-forge")
public class SagaForgeProperties {

  private static final Pattern PACKAGE =
      Pattern.compile("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*");

  /** Whether Saga Forge's auto-configuration is active. */
  private boolean enabled = true;

  /**
   * Packages scanned for saga model classes in addition to the application's auto-configuration
   * packages.
   */
  private List<String> scanPackages = new ArrayList<>();

  private final Storage storage = new Storage();

  private final Runtime runtime = new Runtime();

  private final ApplicationEvents applicationEvents = new ApplicationEvents();

  private final Telemetry telemetry = new Telemetry();

  private final OutcomeEvents outcomeEvents = new OutcomeEvents();
  private final CommandFailedEvents commandFailedEvents = new CommandFailedEvents();
  private final Failures failures = new Failures();
  private final JMolecules jmolecules = new JMolecules();

  private final Recovery recovery = new Recovery();

  private final Operations operations = new Operations();

  private final Metadata metadata = new Metadata();

  /**
   * Checks values the binder cannot check itself.
   *
   * @throws SagaForgeConfigurationException naming the property
   */
  public void validate() {
    for (String name : scanPackages) {
      if (name == null || !PACKAGE.matcher(name).matches()) {
        throw new SagaForgeConfigurationException(
            "saga-forge.scan-packages contains '" + name + "', which is not a Java package name.",
            "List package names such as com.example.orders.");
      }
    }
    Duration backoff = runtime.getMaxTotalRetryBackoff();
    if (backoff == null || backoff.isNegative() || backoff.isZero()) {
      throw new SagaForgeConfigurationException(
          "saga-forge.runtime.max-total-retry-backoff must be a positive duration, but is "
              + backoff
              + ".",
          "Set it to a positive duration such as 30s, or remove it to use the default.");
    }
    requirePositive("saga-forge.recovery.interval", recovery.getInterval());
    requirePositive("saga-forge.recovery.stall-age", recovery.getStallAge());
    requirePositive("saga-forge.recovery.abandonment-age", recovery.getAbandonmentAge());
    requirePositive(
        "saga-forge.telemetry.instance-count-interval", telemetry.getInstanceCountInterval());
    int batchSize = recovery.getBatchSize();
    if (batchSize < 1 || batchSize > RecoverySettings.MAX_BATCH_SIZE) {
      throw new SagaForgeConfigurationException(
          "saga-forge.recovery.batch-size must be between 1 and "
              + RecoverySettings.MAX_BATCH_SIZE
              + ", but is "
              + batchSize
              + ".",
          "Set it to a number such as 100, or remove it to use the default.");
    }
    if (recovery.getAbandonedStartPolicy() == null) {
      throw new SagaForgeConfigurationException(
          "saga-forge.recovery.abandoned-start-policy must be report or fail.",
          "Set it to report or fail, or remove it to use the default (report).");
    }
  }

  private static void requirePositive(String property, Duration value) {
    if (value == null || value.isNegative() || value.isZero()) {
      throw new SagaForgeConfigurationException(
          property + " must be a positive duration, but is " + value + ".",
          "Set it to a positive duration such as 1m, or remove it to use the default.");
    }
  }

  /**
   * The runtime's recovery settings from {@code saga-forge.recovery.*}; call {@link #validate()}
   * first.
   */
  public RecoverySettings recoverySettings() {
    return new RecoverySettings(
        recovery.isEnabled(),
        recovery.getInterval(),
        recovery.getStallAge(),
        recovery.getBatchSize(),
        recovery.getAbandonmentAge(),
        recovery.getAbandonedStartPolicy());
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public List<String> getScanPackages() {
    return scanPackages;
  }

  public void setScanPackages(List<String> scanPackages) {
    this.scanPackages = scanPackages;
  }

  public Storage getStorage() {
    return storage;
  }

  public Runtime getRuntime() {
    return runtime;
  }

  public ApplicationEvents getApplicationEvents() {
    return applicationEvents;
  }

  public Telemetry getTelemetry() {
    return telemetry;
  }

  public OutcomeEvents getOutcomeEvents() {
    return outcomeEvents;
  }

  public CommandFailedEvents getCommandFailedEvents() {
    return commandFailedEvents;
  }

  public Failures getFailures() {
    return failures;
  }

  public JMolecules getJmolecules() {
    return jmolecules;
  }

  public Recovery getRecovery() {
    return recovery;
  }

  public Operations getOperations() {
    return operations;
  }

  public Metadata getMetadata() {
    return metadata;
  }

  /**
   * {@code saga-forge.metadata.*}: process metadata captured from and restored to SLF4J's MDC
   * (specs/019-process-metadata).
   */
  public static class Metadata {

    /**
     * MDC keys captured into, and restored from, saga metadata; empty means no MDC accessor. An
     * application MetadataAccessor bean replaces the MDC accessor.
     */
    private List<String> mdcKeys = new ArrayList<>();

    public List<String> getMdcKeys() {
      return mdcKeys;
    }

    public void setMdcKeys(List<String> mdcKeys) {
      this.mdcKeys = new ArrayList<>(mdcKeys);
    }
  }

  /**
   * {@code saga-forge.recovery.*}: sweeps that resume stalled compensations and handle abandoned
   * starts (specs/015-saga-operations).
   */
  public static class Recovery {

    /** Whether the runtime runs recovery sweeps on its own. */
    private boolean enabled = true;

    /** The time between two sweeps. */
    private Duration interval = Duration.ofMinutes(1);

    /** How long a compensating saga stays unmodified before a sweep resumes it. */
    private Duration stallAge = Duration.ofMinutes(5);

    /** How many sagas of each kind one sweep handles at most. */
    private int batchSize = 100;

    /** How long a created saga with no completed step waits before a sweep handles it. */
    private Duration abandonmentAge = Duration.ofMinutes(15);

    /**
     * What a sweep does with an abandoned start: report logs and counts it, fail ends it FAILED.
     */
    private AbandonedStartPolicy abandonedStartPolicy = AbandonedStartPolicy.REPORT;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public Duration getInterval() {
      return interval;
    }

    public void setInterval(Duration interval) {
      this.interval = interval;
    }

    public Duration getStallAge() {
      return stallAge;
    }

    public void setStallAge(Duration stallAge) {
      this.stallAge = stallAge;
    }

    public int getBatchSize() {
      return batchSize;
    }

    public void setBatchSize(int batchSize) {
      this.batchSize = batchSize;
    }

    public Duration getAbandonmentAge() {
      return abandonmentAge;
    }

    public void setAbandonmentAge(Duration abandonmentAge) {
      this.abandonmentAge = abandonmentAge;
    }

    public AbandonedStartPolicy getAbandonedStartPolicy() {
      return abandonedStartPolicy;
    }

    public void setAbandonedStartPolicy(AbandonedStartPolicy abandonedStartPolicy) {
      this.abandonedStartPolicy = abandonedStartPolicy;
    }
  }

  /** {@code saga-forge.operations.*}: the sagas Actuator endpoint (specs/015-saga-operations). */
  public static class Operations {

    /** Whether the sagas endpoint shows a saga's context values; they may hold personal data. */
    private boolean exposeContextValues;

    public boolean isExposeContextValues() {
      return exposeContextValues;
    }

    public void setExposeContextValues(boolean exposeContextValues) {
      this.exposeContextValues = exposeContextValues;
    }
  }

  /**
   * {@code saga-forge.command-failed-events.*}: the event announcing that an outbox command no saga
   * sent failed for good (specs/022-outbox-failure-policy).
   */
  public static class CommandFailedEvents {

    /**
     * Whether an outbox command no saga sent that failed for good is announced as a CommandFailed
     * event, in the transaction that sets it aside.
     */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }

  /**
   * {@code saga-forge.failures.*}: how failed attempts of steps and outbox commands are classified
   * (specs/022-outbox-failure-policy).
   */
  public static class Failures {

    /**
     * Exception types (fully qualified class names) whose failures are final: not retried, the
     * sending saga compensates at once. Matched along the cause chain, subclasses included.
     */
    private List<String> finalTypes = new ArrayList<>();

    /**
     * Exception types (fully qualified class names) whose failures are transient: retried within
     * the retry budget. Matched along the cause chain, subclasses included.
     */
    private List<String> transientTypes = new ArrayList<>();

    private final Resilience4j resilience4j = new Resilience4j();

    public List<String> getFinalTypes() {
      return finalTypes;
    }

    public void setFinalTypes(List<String> finalTypes) {
      this.finalTypes = finalTypes;
    }

    public List<String> getTransientTypes() {
      return transientTypes;
    }

    public void setTransientTypes(List<String> transientTypes) {
      this.transientTypes = transientTypes;
    }

    public Resilience4j getResilience4j() {
      return resilience4j;
    }

    /** {@code saga-forge.failures.resilience4j.*}. */
    public static class Resilience4j {

      /**
       * Whether an open circuit breaker (CallNotPermittedException) and a full bulkhead
       * (BulkheadFullException) are classified transient, when Resilience4j is on the class path.
       */
      private boolean enabled = true;

      public boolean isEnabled() {
        return enabled;
      }

      public void setEnabled(boolean enabled) {
        this.enabled = enabled;
      }
    }
  }

  /**
   * {@code saga-forge.outcome-events.*}: the events announcing how a saga ended
   * (specs/011-saga-outcome-events).
   */
  public static class OutcomeEvents {

    /**
     * Whether a saga reaching a terminal status records an outcome event (SagaCompleted,
     * SagaFailed, SagaCompensated).
     */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }

  /**
   * {@code saga-forge.jmolecules.*}: jMolecules' markers as a vocabulary
   * (specs/016-marker-spi-jmolecules), when saga-forge-jmolecules is on the class path.
   */
  public static class JMolecules {

    /**
     * Whether jMolecules' aggregate, event, command and command handler markers are recognised when
     * saga-forge-jmolecules is on the class path.
     */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /**
     * Whether a jMolecules domain event's namespace and name become its stable message name. Off by
     * default, since turning it on changes the payload type stored for such events.
     */
    private boolean eventNames;

    public boolean isEventNames() {
      return eventNames;
    }

    public void setEventNames(boolean eventNames) {
      this.eventNames = eventNames;
    }
  }

  /** {@code saga-forge.storage.*}. */
  public static class Storage {

    /**
     * Which storage module to use when several are on the class path; detected when only one is.
     */
    private StorageType type;

    private final Postgres postgres = new Postgres();

    public StorageType getType() {
      return type;
    }

    public void setType(StorageType type) {
      this.type = type;
    }

    public Postgres getPostgres() {
      return postgres;
    }
  }

  /** {@code saga-forge.storage.postgres.*}. */
  public static class Postgres {

    /**
     * How the starter treats Saga Forge's schema at startup: never (check the tables exist), always
     * (create them in an empty database), validate (check the schema, change nothing) or migrate
     * (apply Saga Forge's versioned migrations with Flyway, then check).
     */
    private SchemaInitialization initializeSchema = SchemaInitialization.NEVER;

    /** {@code saga-forge.storage.postgres.migration.*}. */
    private final Migration migration = new Migration();

    public SchemaInitialization getInitializeSchema() {
      return initializeSchema;
    }

    public void setInitializeSchema(SchemaInitialization initializeSchema) {
      this.initializeSchema = initializeSchema;
    }

    public Migration getMigration() {
      return migration;
    }
  }

  /**
   * {@code saga-forge.storage.postgres.migration.*}: how {@code initialize-schema=migrate} applies
   * Saga Forge's migrations ({@code specs/018-versioned-schema-migrations}).
   */
  public static class Migration {

    /** Saga Forge's own Flyway history table, kept apart from the application's. */
    // PostgresSchema.DEFAULT_HISTORY_TABLE, spelled out: the Postgres module is optional here.
    private String historyTable = "saga_forge_schema_history";

    /**
     * The Saga Forge schema version an existing database without Saga Forge's history is at.
     * Replaces detection from the tables' shape; used only while the history table does not exist.
     */
    private Integer baselineVersion;

    public String getHistoryTable() {
      return historyTable;
    }

    public void setHistoryTable(String historyTable) {
      this.historyTable = historyTable;
    }

    public Integer getBaselineVersion() {
      return baselineVersion;
    }

    public void setBaselineVersion(Integer baselineVersion) {
      this.baselineVersion = baselineVersion;
    }
  }

  /** {@code saga-forge.runtime.*}. */
  public static class Runtime {

    /** Longest total wait a step's retry policy may add up to; longer policies fail startup. */
    private Duration maxTotalRetryBackoff = Duration.ofSeconds(30);

    public Duration getMaxTotalRetryBackoff() {
      return maxTotalRetryBackoff;
    }

    public void setMaxTotalRetryBackoff(Duration maxTotalRetryBackoff) {
      this.maxTotalRetryBackoff = maxTotalRetryBackoff;
    }
  }

  /** {@code saga-forge.application-events.*}. */
  public static class ApplicationEvents {

    /**
     * How domain events recorded in saga units of work reach Spring application-event listeners.
     */
    private ApplicationEventsMode mode = ApplicationEventsMode.IN_TRANSACTION;

    public ApplicationEventsMode getMode() {
      return mode;
    }

    public void setMode(ApplicationEventsMode mode) {
      this.mode = mode;
    }

    /** {@code saga-forge.application-events.inbound.*}. */
    private final Inbound inbound = new Inbound();

    public Inbound getInbound() {
      return inbound;
    }
  }

  /** {@code saga-forge.application-events.inbound.*} ({@code specs/014-publish-once}). */
  public static class Inbound {

    /**
     * Whether events published through Spring's ApplicationEventPublisher (also Spring Data
     * {@code @DomainEvents}) whose type a saga has a step for are stored for delivery to sagas, in
     * the publishing transaction.
     */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }

  /** Storage modules the starter can select. */
  public enum StorageType {
    /** {@code saga-forge-storage-postgres}. */
    POSTGRES
  }

  /** Schema initialization policies. */
  public enum SchemaInitialization {
    /**
     * Never create tables; missing tables fail startup. The schema is also checked and differences
     * are logged as warnings, never failing startup. The default.
     */
    NEVER,
    /**
     * Create Saga Forge's tables from schema.sql when they do not exist yet; never alters existing
     * tables. For development.
     */
    ALWAYS,
    /**
     * Check that the schema has every table, column and constraint this release needs; fail startup
     * listing every difference. Never writes. For schemas applied by other means.
     */
    VALIDATE,
    /**
     * Apply Saga Forge's missing versioned migrations with Flyway, under Saga Forge's own history
     * table and after the application's own migrations, then check. Needs flyway-core and
     * flyway-database-postgresql.
     */
    MIGRATE
  }

  /**
   * OpenTelemetry instrumentation of the runtime and the transport ({@code
   * specs/010-otel-observability}).
   */
  public static class Telemetry {

    /**
     * Whether the application's OpenTelemetry instance is handed to the runtime and the transport.
     */
    private boolean enabled = true;

    /**
     * Record saga event and command contents ({@code toString}, at most 1,000 characters) on spans.
     */
    private boolean recordContents;

    /** Record association values (an order id, say) on spans. */
    private boolean recordAssociationValues;

    /**
     * Record failure messages and exception events on spans; the failure's type is always recorded.
     */
    private boolean recordFailureMessages;

    /** How often the saga_forge.instances gauge recounts the saga instances by status. */
    private Duration instanceCountInterval = SagaTelemetrySettings.DEFAULT_INSTANCE_COUNT_INTERVAL;

    private final Signal tracing = new Signal();

    private final Signal metrics = new Signal();

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public boolean isRecordContents() {
      return recordContents;
    }

    public void setRecordContents(boolean recordContents) {
      this.recordContents = recordContents;
    }

    public boolean isRecordAssociationValues() {
      return recordAssociationValues;
    }

    public void setRecordAssociationValues(boolean recordAssociationValues) {
      this.recordAssociationValues = recordAssociationValues;
    }

    public boolean isRecordFailureMessages() {
      return recordFailureMessages;
    }

    public void setRecordFailureMessages(boolean recordFailureMessages) {
      this.recordFailureMessages = recordFailureMessages;
    }

    public Duration getInstanceCountInterval() {
      return instanceCountInterval;
    }

    public void setInstanceCountInterval(Duration instanceCountInterval) {
      this.instanceCountInterval = instanceCountInterval;
    }

    public Signal getTracing() {
      return tracing;
    }

    public Signal getMetrics() {
      return metrics;
    }
  }

  /** One telemetry signal that can be switched off. */
  public static class Signal {

    /** Whether this signal is recorded. */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }
}
