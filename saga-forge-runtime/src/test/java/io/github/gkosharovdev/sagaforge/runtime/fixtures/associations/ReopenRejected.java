package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;

/**
 * The reopen of one change request was rejected: compensates, stepped on {@code changeRequestId}.
 */
@DomainEvent(aggregate = Booking.class)
public record ReopenRejected(@AggregateIdentifier String bookingId, String changeRequestId) {}
