package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;

/** A claim on the booking was released: stepped on {@code bookingId}. */
@DomainEvent(aggregate = Booking.class)
public record ClaimReleased(@AggregateIdentifier String bookingId, String claimId) {}
