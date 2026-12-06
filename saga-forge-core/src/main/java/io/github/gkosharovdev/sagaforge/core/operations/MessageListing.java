package io.github.gkosharovdev.sagaforge.core.operations;

import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageQuery;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import java.util.EnumSet;
import java.util.Set;

/**
 * What an operator lists ({@code specs/023-message-operations} FR-001): messages matching every
 * given criterion, in store order, a page at a time.
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code statuses} is
 * {@code null}, only one of {@code sourceSagaType} and {@code sourceSagaId} is given, or {@code
 * limit} is outside 1 to {@link #MAX_LIMIT}.
 *
 * @param statuses statuses to include; empty means {@link MessageStatus#SET_ASIDE} only
 * @param kind only this kind; {@code null} for any
 * @param payloadType only this payload type; {@code null} for any
 * @param sourceSagaType only messages produced by this saga type; both or neither with {@code
 *     sourceSagaId}
 * @param sourceSagaId only messages produced by this saga instance
 * @param orderingKey only this ordering key; {@code null} for any
 * @param limit the page size, 1 to {@link #MAX_LIMIT}
 * @param cursor where the page starts; {@code null} for the first page
 */
public record MessageListing(
    Set<MessageStatus> statuses,
    MessageKind kind,
    String payloadType,
    String sourceSagaType,
    String sourceSagaId,
    String orderingKey,
    int limit,
    MessageCursor cursor) {

  /** The largest {@link #limit()}. */
  public static final int MAX_LIMIT = 500;

  /** The default {@link #limit()}. */
  public static final int DEFAULT_LIMIT = 50;

  public MessageListing {
    Checks.nonNull(statuses, "statuses");
    statuses =
        statuses.isEmpty() ? Set.of(MessageStatus.SET_ASIDE) : Set.copyOf(EnumSet.copyOf(statuses));
    if ((sourceSagaType == null) != (sourceSagaId == null)) {
      throw new IllegalArgumentException(
          "sourceSagaType and sourceSagaId must be both present or both absent");
    }
    if (limit < 1 || limit > MAX_LIMIT) {
      throw new IllegalArgumentException(
          "limit must be between 1 and " + MAX_LIMIT + ", but is " + limit);
    }
  }

  /**
   * @return a builder listing set-aside messages, {@link #DEFAULT_LIMIT} per page
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * @return the store query for this page, without payloads
   */
  public MessageQuery toQuery() {
    MessageQuery.Builder query = MessageQuery.builder().limit(limit).includePayload(false);
    MessageStatus[] more = statuses.stream().skip(1).toArray(MessageStatus[]::new);
    query.statuses(statuses.iterator().next(), more);
    if (sourceSagaId != null) {
      query.sourceSaga(sourceSagaType, sourceSagaId);
    }
    return query
        .kind(kind)
        .payloadType(payloadType)
        .orderingKey(orderingKey)
        .afterPosition(cursor == null ? 0 : cursor.afterPosition())
        .build();
  }

  /** Builds a {@link MessageListing}. */
  public static final class Builder {
    private Set<MessageStatus> statuses = Set.of();
    private MessageKind kind;
    private String payloadType;
    private String sourceSagaType;
    private String sourceSagaId;
    private String orderingKey;
    private int limit = DEFAULT_LIMIT;
    private MessageCursor cursor;

    private Builder() {}

    /**
     * @param first a status to include
     * @param more further statuses
     * @return this builder
     */
    public Builder statuses(MessageStatus first, MessageStatus... more) {
      this.statuses = EnumSet.of(first, more);
      return this;
    }

    /**
     * @param statuses the statuses to include; empty for set-aside only
     * @return this builder
     */
    public Builder statuses(Set<MessageStatus> statuses) {
      this.statuses = Set.copyOf(statuses);
      return this;
    }

    /**
     * @param kind the kind, or {@code null} for any
     * @return this builder
     */
    public Builder kind(MessageKind kind) {
      this.kind = kind;
      return this;
    }

    /**
     * @param type the payload type, or {@code null} for any
     * @return this builder
     */
    public Builder payloadType(String type) {
      this.payloadType = type;
      return this;
    }

    /**
     * @param sagaType the producing saga type
     * @param sagaId the producing saga instance
     * @return this builder
     */
    public Builder sourceSaga(String sagaType, String sagaId) {
      this.sourceSagaType = sagaType;
      this.sourceSagaId = sagaId;
      return this;
    }

    /**
     * @param key the ordering key, or {@code null} for any
     * @return this builder
     */
    public Builder orderingKey(String key) {
      this.orderingKey = key;
      return this;
    }

    /**
     * @param max the page size
     * @return this builder
     */
    public Builder limit(int max) {
      this.limit = max;
      return this;
    }

    /**
     * @param after where the page starts, or {@code null} for the first page
     * @return this builder
     */
    public Builder cursor(MessageCursor after) {
      this.cursor = after;
      return this;
    }

    /**
     * @return the listing
     */
    public MessageListing build() {
      return new MessageListing(
          statuses, kind, payloadType, sourceSagaType, sourceSagaId, orderingKey, limit, cursor);
    }
  }
}
