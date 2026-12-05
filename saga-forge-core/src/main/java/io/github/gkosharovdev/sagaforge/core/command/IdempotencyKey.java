package io.github.gkosharovdev.sagaforge.core.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The sender's idempotency key for one command ({@code specs/021-sender-command-identity}): the
 * business facts that make two sends the same command, for example a request id, or a booking id
 * and a due date. Passed to {@link CommandGateway#send(Object, IdempotencyKey)} or {@link
 * CommandGateway#schedule(Object, java.time.Instant, IdempotencyKey)}, it decides the command's
 * {@link CommandId} ({@link CommandId#keyed(Class, IdempotencyKey)}) and its stored message id, so
 * the same key sent twice stores and handles the command at most once while its message is
 * retained.
 *
 * <p>A key is not secret: its parts end up, hashed, in the stored message id, and as text in logs
 * and telemetry. Do not put personal data or credentials in it.
 *
 * <p>The order of parts matters: {@code of("a", "b")} and {@code of("b", "a")} are different keys,
 * and {@code of("a/b")} differs from {@code of("a", "b")}.
 *
 * <p>The canonical constructor copies {@code parts} and throws {@link IllegalArgumentException} if
 * it has no part or more than {@value #MAX_PARTS}, or a part is {@code null}, blank or longer than
 * {@value #MAX_PART_LENGTH} characters.
 *
 * @param parts the key's parts, in order; 1 to {@value #MAX_PARTS}, each non-blank and at most
 *     {@value #MAX_PART_LENGTH} characters
 */
public record IdempotencyKey(List<String> parts) {

  /** The largest number of parts a key may have. */
  public static final int MAX_PARTS = 16;

  /** The longest part a key may have, in characters. */
  public static final int MAX_PART_LENGTH = 1_024;

  /** Validates and copies {@code parts}. */
  public IdempotencyKey {
    if (parts == null || parts.isEmpty()) {
      throw new IllegalArgumentException("an idempotency key needs at least one part");
    }
    if (parts.size() > MAX_PARTS) {
      throw new IllegalArgumentException(
          "an idempotency key has at most " + MAX_PARTS + " parts, but has " + parts.size());
    }
    List<String> copy = new ArrayList<>(parts.size());
    for (int i = 0; i < parts.size(); i++) {
      String part = parts.get(i);
      int number = i + 1;
      if (part == null || part.isBlank()) {
        throw new IllegalArgumentException(
            "part " + number + " of an idempotency key must not be null or blank");
      }
      if (part.length() > MAX_PART_LENGTH) {
        throw new IllegalArgumentException(
            "part "
                + number
                + " of an idempotency key has "
                + part.length()
                + " characters, more than "
                + MAX_PART_LENGTH);
      }
      copy.add(part);
    }
    parts = Collections.unmodifiableList(copy);
  }

  /**
   * @param first the first part; non-blank
   * @param more further parts, in order; each non-blank
   * @return the key of those parts
   * @throws IllegalArgumentException if a part is {@code null}, blank or too long, or there are
   *     more than {@value #MAX_PARTS} parts
   */
  public static IdempotencyKey of(String first, String... more) {
    List<String> parts = new ArrayList<>(1 + (more == null ? 0 : more.length));
    parts.add(first);
    if (more != null) {
      Collections.addAll(parts, more);
    }
    return new IdempotencyKey(parts);
  }

  /**
   * @return the parts joined with {@code /}, for logs only; not unambiguous
   */
  @Override
  public String toString() {
    return String.join("/", parts);
  }
}
