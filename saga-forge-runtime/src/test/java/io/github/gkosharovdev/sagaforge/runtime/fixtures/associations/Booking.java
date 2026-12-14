package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;

/** The aggregate the reopen events belong to; it has no handlers. */
@Aggregate
public final class Booking {

  @AggregateIdentifier private String bookingId;
}
