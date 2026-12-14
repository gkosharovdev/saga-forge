package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;

/** The reopen of one change request is done: ends the saga, stepped on {@code changeRequestId}. */
@DomainEvent(aggregate = Booking.class)
public record ReopenDone(@AggregateIdentifier String bookingId, String changeRequestId) {}
