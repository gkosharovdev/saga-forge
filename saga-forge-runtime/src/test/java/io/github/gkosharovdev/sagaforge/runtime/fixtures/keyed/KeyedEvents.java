package io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import java.time.Instant;

/** The events of {@link KeyedSaga}. */
public final class KeyedEvents {

  private KeyedEvents() {}

  /**
   * Starts the saga: sends {@code Open} and twice {@code Note} with {@code key}, schedules {@code
   * Remind} twice with {@code key} at {@code at}, and reschedules it to {@code movedAt} when that
   * is not {@code null}.
   */
  @DomainEvent(aggregate = Inquiry.class)
  public record Started(
      @AggregateIdentifier String inquiryId, String key, Instant at, Instant movedAt) {}

  /** Reschedules the {@code Remind} scheduled with {@code key} to {@code at}. */
  @DomainEvent(aggregate = Inquiry.class)
  public record Moved(@AggregateIdentifier String inquiryId, String key, Instant at) {}

  /** Ends the saga. */
  @DomainEvent(aggregate = Inquiry.class)
  public record Finished(@AggregateIdentifier String inquiryId) {}
}
