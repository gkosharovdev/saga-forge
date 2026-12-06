package io.github.gkosharovdev.sagaforge.core.operations;

import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import java.util.List;
import java.util.Optional;

/**
 * One page of a message listing ({@code specs/023-message-operations} FR-001).
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if an argument is {@code
 * null}.
 *
 * @param messages the messages, in store order, without payloads; copied
 * @param next where the next page starts; present if and only if this page was full
 */
public record MessagePage(List<StoredMessage> messages, Optional<MessageCursor> next) {

  public MessagePage {
    Checks.nonNull(messages, "messages");
    Checks.nonNull(next, "next");
    messages = List.copyOf(messages);
  }

  /**
   * @param messages the messages read, at most {@code limit}
   * @param limit the listing's page size
   * @return the page, with a cursor after the last message if {@code messages} is full
   */
  public static MessagePage of(List<StoredMessage> messages, int limit) {
    Optional<MessageCursor> next =
        messages.size() < limit || messages.isEmpty()
            ? Optional.empty()
            : Optional.of(new MessageCursor(messages.get(messages.size() - 1).position()));
    return new MessagePage(messages, next);
  }
}
