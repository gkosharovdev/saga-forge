package io.github.gkosharovdev.sagaforge.example.spring.commands;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;

/** Asks {@code CustomerNotifications} to mail the receipt of a completed order. */
@Command(delivery = CommandDelivery.OUTBOX)
public record SendReceiptCommand(String orderId) {}
