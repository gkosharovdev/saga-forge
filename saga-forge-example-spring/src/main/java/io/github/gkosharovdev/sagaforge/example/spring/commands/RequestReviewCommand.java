package io.github.gkosharovdev.sagaforge.example.spring.commands;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;

/** Asks {@code CustomerNotifications} to ask the customer for a review of a delivered order. */
@Command(delivery = CommandDelivery.OUTBOX)
public record RequestReviewCommand(String orderId) {}
