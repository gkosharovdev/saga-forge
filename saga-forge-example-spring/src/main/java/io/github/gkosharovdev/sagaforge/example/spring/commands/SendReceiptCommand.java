package io.github.gkosharovdev.sagaforge.example.spring.commands;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.example.spring.MailboxUnavailableException;

/**
 * Asks {@code CustomerNotifications} to mail the receipt of a completed order. Its own retry
 * budget: three attempts, a second apart then two, when the mail service is unavailable; the
 * transport's global settings apply to every other outbox command.
 */
@Command(
    delivery = CommandDelivery.OUTBOX,
    retry =
        @RetryPolicy(
            maxAttempts = 3,
            initialBackoffMillis = 1_000,
            multiplier = 2.0,
            maxBackoffMillis = 10_000,
            retryOn = MailboxUnavailableException.class))
public record SendReceiptCommand(String orderId) {}
