package io.github.gkosharovdev.sagaforge.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.operations.InstanceCounts;
import io.github.gkosharovdev.sagaforge.core.operations.SagaInstancePage;
import io.github.gkosharovdev.sagaforge.core.operations.SagaInstanceQuery;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaCompensated;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaFailed;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaLifecycleEntry;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenFixture;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenScript;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The write recording a failure keeps the failed attempt's associations, so the outcome event
 * carries them: contract rules C6 and C9 ({@code specs/025-additional-associations} T016, FR-005).
 */
class AssociationFailureTest {

  private static final Map<String, String> BOTH =
      Map.of("bookingId", "b-1", "changeRequestId", "r-1");

  private final ReopenFixture fixture = new ReopenFixture();

  @Test
  @DisplayName("a final failure of the start step: FAILED keeps the added association")
  void finalStartFailure() {
    fixture.script().failStart(new ReopenScript.Refused());

    SagaHandlingResult result = fixture.request("b-1", "r-1");

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.FAILED);
    assertFailedWith(result.sagaId(), BOTH);
  }

  @Test
  @DisplayName("an unclassified failure of the start step: FAILED keeps the added association")
  void unclassifiedStartFailure() {
    fixture.script().failStart(new IllegalStateException("unclassified"));

    SagaHandlingResult result = fixture.request("b-1", "r-1");

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.FAILED);
    assertFailedWith(result.sagaId(), BOTH);
  }

  @Test
  @DisplayName("a final failure after an earlier commit: compensation keeps the added association")
  void finalFailureCompensates() {
    String sagaId = fixture.request("b-1", "r-1").sagaId();
    fixture.script().failClaim(new ReopenScript.Refused());

    SagaHandlingResult result = ReopenFixture.only(fixture.claimReleased("b-1", "c-1"));

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.COMPENSATED);
    Map<String, String> all =
        Map.of("bookingId", "b-1", "changeRequestId", "r-1", "claimId", "c-1");
    SagaInstance instance = fixture.committed(sagaId);
    assertThat(instance.status()).isEqualTo(SagaStatus.COMPENSATED);
    assertThat(instance.associations()).containsExactlyInAnyOrderEntriesOf(all);
    assertThat(fixture.outbox().outcomes())
        .singleElement()
        .isInstanceOfSatisfying(
            SagaCompensated.class,
            compensated ->
                assertThat(compensated.associations()).containsExactlyInAnyOrderEntriesOf(all));
  }

  @Test
  @DisplayName("a conflicted unit of work (NOT_HANDLED) keeps nothing")
  void conflictKeepsNothing() {
    String sagaId = fixture.request("b-1", "r-1").sagaId();
    fixture.storage().conflictOnNextSave(sagaId);

    SagaHandlingResult result = ReopenFixture.only(fixture.claimReleased("b-1", "c-1"));

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.NOT_HANDLED);
    assertThat(fixture.committed(sagaId).associations()).containsExactlyInAnyOrderEntriesOf(BOTH);
  }

  @Test
  @DisplayName(
      "an association the stored instance holds with another value is not kept, and logged")
  void differingValueNotKept() {
    DivergingStorage[] diverging = new DivergingStorage[1];
    fixture.withStorage(
        storage -> diverging[0] = new DivergingStorage(storage, "changeRequestId", "r-stored"));
    fixture.script().failStart(new ReopenScript.Refused(), () -> diverging[0].arm());

    SagaHandlingResult result = fixture.request("b-1", "r-1");

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.FAILED);

    assertThat(fixture.logger().byEvent("saga.association.notKept"))
        .singleElement()
        .satisfies(
            logged ->
                assertThat(logged.keys())
                    .containsEntry("property", "changeRequestId")
                    .containsEntry("stored", "r-stored")
                    .containsEntry("requested", "r-1"));
  }

  /**
   * Reads every locked instance with {@code property=value} added once armed: stands in for another
   * process that associated the instance between the rolled-back attempt and the failure write.
   */
  private static final class DivergingStorage implements StorageProvider {

    private final StorageProvider delegate;
    private final String property;
    private final String value;
    private boolean armed;

    DivergingStorage(StorageProvider delegate, String property, String value) {
      this.delegate = delegate;
      this.property = property;
      this.value = value;
    }

    void arm() {
      armed = true;
    }

    @Override
    public Optional<SagaInstance> findByIdAndLock(String sagaId) {
      Optional<SagaInstance> locked = delegate.findByIdAndLock(sagaId);
      if (!armed) {
        return locked;
      }
      return locked.map(
          instance -> {
            Map<String, String> widened = new LinkedHashMap<>(instance.associations());
            widened.put(property, value);
            return instance.withAssociations(widened);
          });
    }

    @Override
    public void save(SagaInstance instance, List<SagaLifecycleEntry> newEntries) {
      delegate.save(instance, newEntries);
    }

    @Override
    public Optional<SagaInstance> findById(String sagaId) {
      return delegate.findById(sagaId);
    }

    @Override
    public List<SagaInstance> findByAssociation(
        String associationProperty, String associationValue) {
      return delegate.findByAssociation(associationProperty, associationValue);
    }

    @Override
    public void delete(String sagaId) {
      delegate.delete(sagaId);
    }

    @Override
    public SagaInstancePage find(SagaInstanceQuery query) {
      return delegate.find(query);
    }

    @Override
    public InstanceCounts countByStatus(Set<String> sagaTypes) {
      return delegate.countByStatus(sagaTypes);
    }

    @Override
    public List<SagaLifecycleEntry> history(String sagaId) {
      return delegate.history(sagaId);
    }
  }

  private void assertFailedWith(String sagaId, Map<String, String> associations) {
    SagaInstance instance = fixture.committed(sagaId);
    assertThat(instance.status()).isEqualTo(SagaStatus.FAILED);
    assertThat(instance.associations()).containsExactlyInAnyOrderEntriesOf(associations);
    assertThat(fixture.outbox().outcomes())
        .singleElement()
        .isInstanceOfSatisfying(
            SagaFailed.class,
            failed ->
                assertThat(failed.associations()).containsExactlyInAnyOrderEntriesOf(associations));
  }
}
