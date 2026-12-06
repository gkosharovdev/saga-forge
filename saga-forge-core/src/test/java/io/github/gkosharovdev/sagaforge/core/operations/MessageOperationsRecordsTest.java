package io.github.gkosharovdev.sagaforge.core.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageQuery;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.NewMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** The operator records of {@code specs/023-message-operations} data-model.md. */
class MessageOperationsRecordsTest {

  private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");
  private static final OperatorRequest REQUEST = new OperatorRequest("alice", "service restored");

  static StoredMessage stored(long position) {
    return StoredMessage.appended(
        position,
        new NewMessage(
            "m-" + position,
            MessageKind.EVENT,
            "com.example.Paid",
            "p",
            null,
            null,
            null,
            null,
            NOW));
  }

  @Nested
  @DisplayName("OperatorAction")
  class Actions {

    @Test
    @DisplayName("of copies the request's operator and reason")
    void of() {
      OperatorAction action = OperatorAction.of(OperatorActionKind.DISCARDED, REQUEST, NOW);
      assertThat(action)
          .isEqualTo(
              new OperatorAction(OperatorActionKind.DISCARDED, "alice", "service restored", NOW));
    }

    @Test
    @DisplayName("null kind or time, blank or too long operator or reason are refused")
    void refused() {
      assertThatThrownBy(() -> new OperatorAction(null, "a", "r", NOW))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> new OperatorAction(OperatorActionKind.REDELIVERED, "a", "r", null))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> new OperatorAction(OperatorActionKind.REDELIVERED, " ", "r", NOW))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> new OperatorAction(OperatorActionKind.REDELIVERED, "a", "", NOW))
          .isInstanceOf(IllegalArgumentException.class);
      String longOperator = "o".repeat(OperatorRequest.MAX_OPERATOR_LENGTH + 1);
      assertThatThrownBy(
              () -> new OperatorAction(OperatorActionKind.REDELIVERED, longOperator, "r", NOW))
          .isInstanceOf(IllegalArgumentException.class);
      String longReason = "r".repeat(OperatorRequest.MAX_REASON_LENGTH + 1);
      assertThatThrownBy(
              () -> new OperatorAction(OperatorActionKind.REDELIVERED, "a", longReason, NOW))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> OperatorAction.of(OperatorActionKind.DISCARDED, null, NOW))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  @DisplayName("MessageOperationResult")
  class Results {

    @Test
    @DisplayName("Applied needs a message and reports applied")
    void applied() {
      assertThat(new MessageOperationResult.Applied(stored(1)).applied()).isTrue();
      assertThatThrownBy(() -> new MessageOperationResult.Applied(null))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("NotApplied: status absent exactly for NOT_FOUND and NOT_SUPPORTED")
    void status() {
      assertThat(MessageOperationResult.NotApplied.of(MessageRejection.NOT_FOUND).applied())
          .isFalse();
      assertThat(MessageOperationResult.NotApplied.of(MessageRejection.NOT_SUPPORTED).reason())
          .isEqualTo(MessageRejection.NOT_SUPPORTED);
      assertThat(
              MessageOperationResult.NotApplied.wrongStatus(MessageStatus.CONSUMED).actualStatus())
          .isEqualTo(MessageStatus.CONSUMED);
      assertThatThrownBy(
              () ->
                  new MessageOperationResult.NotApplied(
                      MessageRejection.NOT_FOUND, MessageStatus.CONSUMED, null))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(
              () ->
                  new MessageOperationResult.NotApplied(MessageRejection.WRONG_STATUS, null, null))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> new MessageOperationResult.NotApplied(null, null, null))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("NotApplied: saga id present exactly for the sender reasons")
    void sagaId() {
      assertThat(
              new MessageOperationResult.NotApplied(
                      MessageRejection.SENDER_REACTED, MessageStatus.SET_ASIDE, "saga-1")
                  .sagaId())
          .isEqualTo("saga-1");
      assertThatThrownBy(
              () ->
                  new MessageOperationResult.NotApplied(
                      MessageRejection.SENDER_REACTION_UNKNOWN, MessageStatus.SET_ASIDE, null))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(
              () ->
                  new MessageOperationResult.NotApplied(
                      MessageRejection.WRONG_STATUS, MessageStatus.CONSUMED, "saga-1"))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  @DisplayName("MessageCursor")
  class Cursors {

    @Test
    @DisplayName("a token reads back as the same cursor")
    void roundTrip() {
      MessageCursor cursor = new MessageCursor(42);
      assertThat(MessageCursor.fromToken(cursor.token())).isEqualTo(cursor);
    }

    @Test
    @DisplayName("a non-positive position and foreign or malformed tokens are refused")
    void refused() {
      assertThatThrownBy(() -> new MessageCursor(0)).isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> MessageCursor.fromToken("not base64 !"))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> MessageCursor.fromToken(new PageCursor(NOW, "s-1").token()))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> MessageCursor.fromToken(" "))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  @DisplayName("MessageListing")
  class Listings {

    @Test
    @DisplayName("defaults to set-aside messages, 50 a page, from the start")
    void defaults() {
      MessageListing listing = MessageListing.builder().build();
      assertThat(listing.statuses()).containsExactly(MessageStatus.SET_ASIDE);
      assertThat(listing.limit()).isEqualTo(MessageListing.DEFAULT_LIMIT);
      MessageQuery query = listing.toQuery();
      assertThat(query.statuses()).containsExactly(MessageStatus.SET_ASIDE);
      assertThat(query.afterPosition()).isZero();
      assertThat(query.includePayload()).isFalse();
    }

    @Test
    @DisplayName("toQuery maps every filter and the cursor")
    void toQuery() {
      MessageQuery query =
          MessageListing.builder()
              .statuses(MessageStatus.CONSUMED, MessageStatus.CANCELLED)
              .kind(MessageKind.COMMAND)
              .payloadType("com.example.Pay")
              .sourceSaga("Saga", "s-1")
              .orderingKey("Order#1")
              .limit(7)
              .cursor(new MessageCursor(9))
              .build()
              .toQuery();
      assertThat(query)
          .isEqualTo(
              new MessageQuery(
                  Set.of(MessageStatus.CONSUMED, MessageStatus.CANCELLED),
                  "Saga",
                  "s-1",
                  "Order#1",
                  "com.example.Pay",
                  7,
                  false,
                  MessageKind.COMMAND,
                  9));
    }

    @Test
    @DisplayName("limits outside 1 to 500 and half a saga pair are refused")
    void refused() {
      assertThatThrownBy(() -> MessageListing.builder().limit(0).build())
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> MessageListing.builder().limit(501).build())
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> MessageListing.builder().sourceSaga("Saga", null).build())
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  @DisplayName("MessagePage")
  class Pages {

    @Test
    @DisplayName("a full page has a cursor after its last message; a short one has none")
    void next() {
      assertThat(MessagePage.of(List.of(stored(3), stored(8)), 2).next())
          .contains(new MessageCursor(8));
      assertThat(MessagePage.of(List.of(stored(3)), 2).next()).isEmpty();
      assertThat(MessagePage.of(List.of(), 2).next()).isEmpty();
    }
  }

  @Nested
  @DisplayName("StoredMessage and MessageQuery additions")
  class StoreAdditions {

    @Test
    @DisplayName("older constructors give no operator state; withOperatorState sets it")
    void operatorState() {
      StoredMessage message = stored(5);
      assertThat(message.setAsideAt()).isNull();
      assertThat(message.senderReaction()).isNull();
      assertThat(message.operatorAction()).isNull();
      OperatorAction action = OperatorAction.of(OperatorActionKind.REDELIVERED, REQUEST, NOW);
      StoredMessage changed =
          message.withOperatorState(NOW, CommandFailureReaction.IGNORED, action);
      assertThat(changed.setAsideAt()).isEqualTo(NOW);
      assertThat(changed.senderReaction()).isEqualTo(CommandFailureReaction.IGNORED);
      assertThat(changed.operatorAction()).isEqualTo(action);
      assertThat(changed.withoutPayload().operatorAction()).isEqualTo(action);
    }

    @Test
    @DisplayName("a query matches by kind and only after its position")
    void queryMatches() {
      MessageQuery commands = MessageQuery.builder().kind(MessageKind.COMMAND).build();
      assertThat(commands.matches(stored(1))).isFalse();
      MessageQuery after = MessageQuery.builder().afterPosition(3).build();
      assertThat(after.matches(stored(3))).isFalse();
      assertThat(after.matches(stored(4))).isTrue();
      assertThatThrownBy(() -> MessageQuery.builder().afterPosition(-1).build())
          .isInstanceOf(IllegalArgumentException.class);
    }
  }
}
