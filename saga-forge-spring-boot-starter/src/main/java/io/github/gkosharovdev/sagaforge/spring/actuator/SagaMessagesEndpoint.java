package io.github.gkosharovdev.sagaforge.spring.actuator;

import io.github.gkosharovdev.sagaforge.core.operations.MessageCursor;
import io.github.gkosharovdev.sagaforge.core.operations.MessageListing;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.operations.MessagePage;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorRequest;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import java.security.Principal;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;

/**
 * The {@code sagamessages} Actuator endpoint over the transport's {@link MessageOperations} ({@code
 * specs/023-message-operations} contracts/actuator-endpoint.md). Reads list set-aside (or other)
 * messages and show one with its payload; the write operation redelivers or discards one message
 * and is off unless the application sets {@code
 * management.endpoint.sagamessages.access=unrestricted}. A write needs an authenticated principal,
 * whose name is recorded as the operator; secure the endpoint with Spring Security.
 *
 * <p>When the application has no operator API for its messages (Spring Modulith interop, or no Saga
 * Forge transport), every operation answers 503 and says why.
 */
@Endpoint(id = "sagamessages", defaultAccess = Access.READ_ONLY)
public class SagaMessagesEndpoint {

  private static final int SERVICE_UNAVAILABLE = 503;
  private static final int UNAUTHORIZED = 401;
  private static final int CONFLICT = 409;

  private static final Map<String, BiFunction<MessageOperations, Write, MessageOperationResult>>
      ACTIONS =
          Map.of(
              "redeliver",
              (operations, write) -> operations.redeliver(write.messageId(), write.request()),
              "discard",
              (operations, write) -> operations.discard(write.messageId(), write.request()));

  private record Write(String messageId, OperatorRequest request) {}

  private final Supplier<Optional<MessageOperations>> operations;
  private final Supplier<String> unavailable;

  /**
   * @param operations the operator API, read on every request; empty when there is none
   * @param unavailable why there is none, the text of the 503 answer
   */
  public SagaMessagesEndpoint(
      Supplier<Optional<MessageOperations>> operations, Supplier<String> unavailable) {
    this.operations = operations;
    this.unavailable = unavailable;
  }

  /** {@code GET /actuator/sagamessages}: one page of messages, set-aside ones by default. */
  @ReadOperation
  public WebEndpointResponse<Map<String, Object>> list(
      String @Nullable [] status,
      @Nullable String kind,
      @Nullable String payloadType,
      @Nullable String sagaType,
      @Nullable String sagaId,
      @Nullable String orderingKey,
      @Nullable Integer limit,
      @Nullable String cursor) {
    Optional<MessageOperations> ops = operations.get();
    if (ops.isEmpty()) {
      return unavailable();
    }
    MessageListing listing;
    try {
      listing = listing(status, kind, payloadType, sagaType, sagaId, orderingKey, limit, cursor);
    } catch (IllegalArgumentException bad) {
      return badRequest(bad.getMessage());
    }
    MessagePage page = ops.get().list(listing);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("messages", page.messages().stream().map(SagaMessagesEndpoint::message).toList());
    body.put("next", page.next().map(MessageCursor::token).orElse(null));
    return new WebEndpointResponse<>(body);
  }

  /**
   * {@code GET /actuator/sagamessages/{messageId}}: the message with its payload; 404 if unknown.
   */
  @ReadOperation
  public WebEndpointResponse<Map<String, Object>> view(@Selector String messageId) {
    Optional<MessageOperations> ops = operations.get();
    if (ops.isEmpty()) {
      return unavailable();
    }
    Optional<StoredMessage> found;
    try {
      found = ops.get().find(messageId);
    } catch (UnsupportedOperationException unsupported) {
      return new WebEndpointResponse<>(
          Map.of("error", "this message store cannot read one message"), SERVICE_UNAVAILABLE);
    }
    if (found.isEmpty()) {
      return new WebEndpointResponse<>(WebEndpointResponse.STATUS_NOT_FOUND);
    }
    Map<String, Object> body = message(found.get());
    body.put("payload", found.get().payload());
    return new WebEndpointResponse<>(body);
  }

  /**
   * {@code POST /actuator/sagamessages/{messageId}/{action}} with {@code {"reason": "..."}}: one
   * redelivery or discard, by the authenticated principal. 401 without a principal, 400 for an
   * unknown action or a blank reason, 404 for an unknown message, 409 when the action does not
   * apply.
   */
  @WriteOperation
  public WebEndpointResponse<Map<String, Object>> act(
      SecurityContext security,
      @Selector String messageId,
      @Selector String action,
      @Nullable String reason) {
    Optional<MessageOperations> ops = operations.get();
    if (ops.isEmpty()) {
      return unavailable();
    }
    Principal principal = security.getPrincipal();
    if (principal == null) {
      return new WebEndpointResponse<>(
          Map.of("error", "a message operation needs an authenticated principal"), UNAUTHORIZED);
    }
    BiFunction<MessageOperations, Write, MessageOperationResult> operation = ACTIONS.get(action);
    if (operation == null) {
      return badRequest("unknown action '" + action + "'; use one of " + actions());
    }
    OperatorRequest request;
    try {
      request = new OperatorRequest(principal.getName(), reason);
    } catch (IllegalArgumentException bad) {
      return badRequest(bad.getMessage());
    }
    MessageOperationResult result = operation.apply(ops.get(), new Write(messageId, request));
    Map<String, Object> body = new LinkedHashMap<>();
    return switch (result) {
      case MessageOperationResult.Applied applied -> {
        body.put("result", "APPLIED");
        body.put("message", message(applied.message()));
        yield new WebEndpointResponse<>(body);
      }
      case MessageOperationResult.NotApplied notApplied -> {
        body.put("result", "NOT_APPLIED");
        body.put("reason", notApplied.reason().name());
        if (notApplied.reason() == MessageRejection.NOT_FOUND) {
          yield new WebEndpointResponse<>(body, WebEndpointResponse.STATUS_NOT_FOUND);
        }
        body.put(
            "status", notApplied.actualStatus() == null ? null : notApplied.actualStatus().name());
        body.put("sagaId", notApplied.sagaId());
        yield new WebEndpointResponse<>(body, CONFLICT);
      }
    };
  }

  private WebEndpointResponse<Map<String, Object>> unavailable() {
    return new WebEndpointResponse<>(Map.of("error", unavailable.get()), SERVICE_UNAVAILABLE);
  }

  private static WebEndpointResponse<Map<String, Object>> badRequest(@Nullable String message) {
    return new WebEndpointResponse<>(
        Map.of("error", String.valueOf(message)), WebEndpointResponse.STATUS_BAD_REQUEST);
  }

  private static MessageListing listing(
      String @Nullable [] status,
      @Nullable String kind,
      @Nullable String payloadType,
      @Nullable String sagaType,
      @Nullable String sagaId,
      @Nullable String orderingKey,
      @Nullable Integer limit,
      @Nullable String cursor) {
    MessageListing.Builder listing = MessageListing.builder();
    if (status != null && status.length > 0) {
      Set<MessageStatus> statuses =
          Arrays.stream(status)
              .flatMap(value -> Arrays.stream(value.split(",")))
              .map(String::trim)
              .map(name -> parse(MessageStatus.class, name, "status"))
              .collect(Collectors.toSet());
      listing.statuses(statuses);
    }
    if (kind != null) {
      listing.kind(parse(MessageKind.class, kind.trim(), "kind"));
    }
    if (payloadType != null) {
      listing.payloadType(payloadType);
    }
    if (sagaType != null || sagaId != null) {
      listing.sourceSaga(sagaType, sagaId);
    }
    if (orderingKey != null) {
      listing.orderingKey(orderingKey);
    }
    if (limit != null) {
      listing.limit(limit);
    }
    if (cursor != null) {
      listing.cursor(MessageCursor.fromToken(cursor));
    }
    return listing.build();
  }

  private static <E extends Enum<E>> E parse(Class<E> type, String name, String parameter) {
    try {
      return Enum.valueOf(type, name);
    } catch (IllegalArgumentException unknown) {
      throw new IllegalArgumentException(
          "unknown "
              + parameter
              + " '"
              + name
              + "'; use one of "
              + List.of(type.getEnumConstants()),
          unknown);
    }
  }

  /** {@code message} without its payload, as the contract shows it. */
  static Map<String, Object> message(StoredMessage message) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("messageId", message.messageId());
    view.put("kind", message.kind().name());
    view.put("payloadType", message.payloadType());
    view.put("orderingKey", message.orderingKey());
    view.put("status", message.status().name());
    view.put("attempts", message.attempts());
    view.put("recordedAt", text(message.recordedAt()));
    view.put("setAsideAt", text(setAsideAt(message)));
    view.put("setAsideReason", message.setAsideReason());
    view.put("lastFailure", failure(message.lastFailure()));
    view.put("sourceSaga", sourceSaga(message));
    view.put(
        "sagaId",
        message.commandId() != null && message.commandId().sagaScoped()
            ? message.commandId().sagaId()
            : null);
    view.put(
        "senderReaction",
        message.senderReaction() == null ? null : message.senderReaction().name());
    view.put("operatorAction", operatorAction(message.operatorAction()));
    return view;
  }

  /** A row set aside before 023 has no {@code setAsideAt}: show its last failure's time. */
  private static @Nullable Instant setAsideAt(StoredMessage message) {
    if (message.setAsideAt() != null) {
      return message.setAsideAt();
    }
    return message.status() == MessageStatus.SET_ASIDE && message.lastFailure() != null
        ? message.lastFailure().at()
        : null;
  }

  private static @Nullable Map<String, Object> failure(@Nullable DeliveryFailure failure) {
    if (failure == null) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("type", failure.exceptionType());
    view.put("message", failure.message());
    view.put("at", text(failure.at()));
    return view;
  }

  private static @Nullable Map<String, Object> sourceSaga(StoredMessage message) {
    if (message.sourceSagaType() == null && message.sourceSagaId() == null) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("type", message.sourceSagaType());
    view.put("id", message.sourceSagaId());
    return view;
  }

  private static @Nullable Map<String, Object> operatorAction(@Nullable OperatorAction action) {
    if (action == null) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("action", action.kind().name());
    view.put("operator", action.operator());
    view.put("reason", action.reason());
    view.put("at", text(action.at()));
    return view;
  }

  private static @Nullable String text(@Nullable Instant at) {
    return at == null ? null : at.toString();
  }

  /** The actions a write accepts. */
  static List<String> actions() {
    return ACTIONS.keySet().stream().sorted().toList();
  }
}
