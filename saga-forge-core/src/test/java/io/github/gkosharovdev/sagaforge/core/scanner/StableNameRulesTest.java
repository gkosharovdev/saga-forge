package io.github.gkosharovdev.sagaforge.core.scanner;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Rules R35 and R36 (specs/024-stable-message-names). */
class StableNameRulesTest {

  @Command(name = "booking.expire-unpaid")
  record ExpireUnpaidBooking(String id) {}

  @Command(name = "booking.expire-unpaid")
  record ExpireUnpaidBookingCopy(String id) {}

  @Command(
      name =
          "io.github.gkosharovdev.sagaforge.core.scanner.StableNameRulesTest$ExpireUnpaidBooking")
  record ClaimsAnotherClassName(String id) {}

  @Command(name = "booking expire")
  record WithWhitespace(String id) {}

  static final class Handlers {
    @CommandHandler
    void handle(ExpireUnpaidBooking command) {}

    @CommandHandler
    void handle(ExpireUnpaidBookingCopy command) {}

    @CommandHandler
    void handle(WithWhitespace command) {}
  }

  @Saga(name = "booking.saga")
  static final class BookingSaga {}

  @Saga(name = "booking.saga")
  static final class OtherBookingSaga {}

  @Saga(name = "")
  static final class UnnamedSaga {}

  @Saga(name = "booking\tsaga")
  static final class BadlyNamedSaga {}

  private final AnnotationScanner scanner = new ReflectiveAnnotationScanner();

  @Test
  @DisplayName("R36: two commands with one name fail validation, naming both classes")
  void duplicateMessageNames() {
    List<String> errors =
        scanner.validateAll(List.of(Handlers.class)).modelErrors().stream()
            .filter(error -> error.contains("R36"))
            .toList();

    assertThat(errors)
        .singleElement()
        .asString()
        .contains("share the name 'booking.expire-unpaid'")
        .contains(ExpireUnpaidBooking.class.getName())
        .contains(ExpireUnpaidBookingCopy.class.getName());
  }

  @Test
  @DisplayName(
      "R36: a name equal to the class name of another model type is a duplicate, even when that"
          + " type declares its own name")
  void nameEqualToAnotherClassName() {
    List<String> errors =
        scanner
            .validateAll(List.of(ClaimsAnotherClassName.class, ExpireUnpaidBooking.class))
            .modelErrors();

    assertThat(errors)
        .singleElement()
        .asString()
        .contains("share the name '" + ExpireUnpaidBooking.class.getName() + "'");
  }

  @Test
  @DisplayName("R36: two sagas with one name fail validation")
  void duplicateSagaNames() {
    assertThat(
            scanner
                .validateAll(List.of(BookingSaga.class, OtherBookingSaga.class, UnnamedSaga.class))
                .modelErrors())
        .contains(
            "Sagas "
                + BookingSaga.class.getName()
                + " and "
                + OtherBookingSaga.class.getName()
                + " share the name 'booking.saga' (R36); give each saga a unique name");
  }

  @Test
  @DisplayName("R35: a name with whitespace or control characters is invalid")
  void invalidNames() {
    assertThat(scanner.validateAll(List.of(Handlers.class)).allErrors())
        .contains(
            "WithWhitespace declares an invalid name 'booking expire' (R35): a name must not"
                + " contain whitespace or control characters");
    assertThat(scanner.validate(BadlyNamedSaga.class).errors())
        .anyMatch(error -> error.contains("declares an invalid name") && error.contains("R35"));
    assertThat(scanner.validate(UnnamedSaga.class).errors())
        .noneMatch(error -> error.contains("R35"));
  }
}
