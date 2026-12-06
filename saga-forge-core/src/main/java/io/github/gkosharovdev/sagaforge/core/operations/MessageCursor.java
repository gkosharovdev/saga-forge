package io.github.gkosharovdev.sagaforge.core.operations;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Where the next page of a message listing starts: after the last listed message's position in the
 * store ({@code specs/023-message-operations} research R6).
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code afterPosition} is
 * not positive.
 *
 * @param afterPosition the last listed message's position
 */
public record MessageCursor(long afterPosition) {

  private static final String PREFIX = "m1:";

  public MessageCursor {
    if (afterPosition < 1) {
      throw new IllegalArgumentException("afterPosition must be positive, but is " + afterPosition);
    }
  }

  /**
   * @return an opaque, URL-safe token for {@link #fromToken(String)}
   */
  public String token() {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString((PREFIX + afterPosition).getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Reads a cursor written by {@link #token()}.
   *
   * @param token a token; non-blank
   * @return the cursor
   * @throws IllegalArgumentException if {@code token} is not one
   */
  public static MessageCursor fromToken(String token) {
    Checks.nonBlank(token, "token", Integer.MAX_VALUE);
    String plain;
    try {
      plain = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException notBase64) {
      throw new IllegalArgumentException("not a message cursor token: " + token, notBase64);
    }
    if (!plain.startsWith(PREFIX)) {
      throw new IllegalArgumentException("not a message cursor token: " + token);
    }
    try {
      return new MessageCursor(Long.parseLong(plain.substring(PREFIX.length())));
    } catch (NumberFormatException notNumber) {
      throw new IllegalArgumentException("not a message cursor token: " + token, notNumber);
    }
  }
}
