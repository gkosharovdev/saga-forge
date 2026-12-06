package io.github.gkosharovdev.sagaforge.core.operations;

import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import java.util.Optional;

/**
 * Operator actions on a transport's stored messages ({@code specs/023-message-operations}): list
 * them, read one, and redeliver or discard a set-aside one, with the operator recorded. The
 * counterpart of {@link SagaOperations} for messages; implemented by a transport (the in-memory
 * transport's {@code MessageStoreQueries}) and by the saga test fixture.
 *
 * <p>Writes apply only to a {@code SET_ASIDE} message, at most once when called concurrently, and
 * report a wrong status as {@link MessageOperationResult.NotApplied} rather than throwing.
 *
 * <p>Thread-safe.
 */
public interface MessageOperations {

  /**
   * @param listing what to list; non-null
   * @return one page, in store order, without payloads
   * @throws IllegalArgumentException if {@code listing} is {@code null}
   */
  MessagePage list(MessageListing listing);

  /**
   * @param messageId the message; non-blank
   * @return the message with its payload (an unreadable payload as its stored text), or empty if no
   *     message has the id
   * @throws IllegalArgumentException if {@code messageId} is blank
   */
  Optional<StoredMessage> find(String messageId);

  /**
   * Makes a set-aside message due again with a fresh attempt count, keeping its last failure, and
   * records the operator. Refused for a saga-scoped command whose sending saga reacted to its
   * failure, or may have ({@link MessageRejection#SENDER_REACTED}, {@link
   * MessageRejection#SENDER_REACTION_UNKNOWN}).
   *
   * @param messageId the message; non-blank
   * @param request who asks and why; non-null
   * @return the result
   * @throws IllegalArgumentException if an argument is blank or {@code null}
   */
  MessageOperationResult redeliver(String messageId, OperatorRequest request);

  /**
   * Withdraws a set-aside message for good: it becomes {@code CANCELLED}, is never delivered and
   * reports nothing to any saga, and the operator is recorded.
   *
   * @param messageId the message; non-blank
   * @param request who asks and why; non-null
   * @return the result
   * @throws IllegalArgumentException if an argument is blank or {@code null}
   */
  MessageOperationResult discard(String messageId, OperatorRequest request);
}
