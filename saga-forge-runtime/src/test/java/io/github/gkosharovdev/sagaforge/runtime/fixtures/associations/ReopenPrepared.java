package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;

/**
 * Recorded by {@link ReopenService} in the start step's unit of work; stepped on {@code
 * changeRequestId}.
 */
@DomainEvent(aggregate = Booking.class)
public record ReopenPrepared(@AggregateIdentifier String bookingId, String changeRequestId) {}
