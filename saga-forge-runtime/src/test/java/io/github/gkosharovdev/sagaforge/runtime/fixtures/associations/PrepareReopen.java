package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;

/** Sent by the start step; {@link ReopenService} records {@link ReopenPrepared}. */
@Command
public record PrepareReopen(String bookingId, String changeRequestId) {}
