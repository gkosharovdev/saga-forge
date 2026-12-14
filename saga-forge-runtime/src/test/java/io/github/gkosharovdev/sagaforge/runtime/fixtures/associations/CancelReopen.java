package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;

/** Sent by the compensation of the start step. */
@Command
public record CancelReopen(String sagaId, String changeRequestId) {}
