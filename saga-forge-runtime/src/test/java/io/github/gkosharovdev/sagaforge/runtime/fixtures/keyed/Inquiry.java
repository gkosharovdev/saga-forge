package io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;

/** The aggregate the keyed-command events belong to (specs/021-sender-command-identity). */
@Aggregate
public final class Inquiry {

  @AggregateIdentifier private String inquiryId;
}
