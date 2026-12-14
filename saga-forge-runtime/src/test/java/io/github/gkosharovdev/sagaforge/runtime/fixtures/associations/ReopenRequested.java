package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;

/** Booking asks to reopen: starts a {@link ReopenSaga} on {@code bookingId}. */
@DomainEvent(aggregate = Booking.class)
public record ReopenRequested(@AggregateIdentifier String bookingId, String changeRequestId) {}
