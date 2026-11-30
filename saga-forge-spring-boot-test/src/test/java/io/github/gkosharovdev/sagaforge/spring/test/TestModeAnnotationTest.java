package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderSaga;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.test.FixtureClock;
import io.github.gkosharovdev.sagaforge.test.SagaExpectationError;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.lang.reflect.Method;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestContextManager;

/**
 * {@code specs/020-spring-context-tests} T035 (FR-003, FR-016, SC-005): {@link
 * AutoConfigureSagaForgeTest} on a {@code @SpringBootTest}, and the reset before every test method.
 *
 * <p>This repository's tests cannot run under {@code SpringExtension} (G-008-04, G-020-06), so this
 * test drives Spring's {@link TestContextManager} by hand, calling what {@code SpringExtension}
 * calls: {@code beforeTestClass}, {@code prepareTestInstance}, and {@code beforeTestMethod} and
 * {@code afterTestMethod} around each test method of {@link AnnotatedSample}.
 */
class TestModeAnnotationTest {

  /** The test-mode context's configuration: the order app, with no data source. */
  static final String NO_DATABASE =
      "spring.autoconfigure.exclude=" + TestApps.NO_DATA_SOURCE + "," + TestApps.NO_MODULITH;

  /** A test class as an application writes it. */
  // tag::annotated-sample[]
  @SpringBootTest(
      classes = OrderTestApp.class,
      webEnvironment = SpringBootTest.WebEnvironment.NONE,
      properties = NO_DATABASE)
  @AutoConfigureSagaForgeTest
  static class AnnotatedSample {

    @Autowired OrderService orders;
    @Autowired SagaFixture sagas;

    void placesAnOrder() {
      sagas
          .whenInvoking(() -> orders.place("a-1"))
          .instance(OrderSaga.class, "a-1")
          .expectStatus(SagaStatus.COMPLETED);
      sagas.clock().advance(Duration.ofHours(1));
    }

    void startsEmpty() {
      assertThatThrownBy(() -> sagas.instance(OrderSaga.class, "a-1"))
          .isInstanceOf(SagaExpectationError.class);
      assertThat(sagas.clock().instant()).isEqualTo(FixtureClock.DEFAULT_START);
      orders.place("a-2");
      assertThat(sagas.instance(OrderSaga.class, "a-2").sagaId()).isEqualTo("saga-1");
    }
  }

  // end::annotated-sample[]

  /** The same configuration, so the same cached context. */
  @SpringBootTest(
      classes = OrderTestApp.class,
      webEnvironment = SpringBootTest.WebEnvironment.NONE,
      properties = NO_DATABASE)
  @AutoConfigureSagaForgeTest
  static class SecondAnnotatedSample {}

  /**
   * Without the annotation; the order app then needs storage of its own, here the application's own
   * in-memory beans.
   */
  @SpringBootTest(
      classes = {OrderTestApp.class, TestModeMisconfigurationTest.OwnStorage.class},
      webEnvironment = SpringBootTest.WebEnvironment.NONE,
      properties = NO_DATABASE)
  static class UnannotatedSample {}

  @Test
  @DisplayName("the fixture is injected and each test method starts empty")
  void annotatedClass() throws Exception {
    TestContextManager manager = new TestContextManager(AnnotatedSample.class);
    manager.beforeTestClass();
    AnnotatedSample sample = new AnnotatedSample();
    manager.prepareTestInstance(sample);
    assertThat(sample.sagas).isNotNull();

    run(manager, sample, "placesAnOrder", sample::placesAnOrder);
    run(manager, sample, "startsEmpty", sample::startsEmpty);
    manager.afterTestClass();
  }

  @Test
  @DisplayName("annotated classes share the cached context; an unannotated one gets its own")
  void contextCache() throws Exception {
    ApplicationContext annotated = context(AnnotatedSample.class);
    ApplicationContext second = context(SecondAnnotatedSample.class);
    ApplicationContext unannotated = context(UnannotatedSample.class);

    assertThat(second).isSameAs(annotated);
    assertThat(unannotated).isNotSameAs(annotated);
    assertThat(unannotated.containsBean(SagaForgeTestMode.BEAN_NAME)).isFalse();
    assertThat(annotated.containsBean(SagaForgeTestMode.BEAN_NAME)).isTrue();
  }

  private static ApplicationContext context(Class<?> testClass) throws Exception {
    TestContextManager manager = new TestContextManager(testClass);
    manager.beforeTestClass();
    Object instance = testClass.getDeclaredConstructor().newInstance();
    manager.prepareTestInstance(instance);
    ApplicationContext context = manager.getTestContext().getApplicationContext();
    manager.afterTestClass();
    return context;
  }

  private static void run(TestContextManager manager, Object sample, String name, Runnable body)
      throws Exception {
    Method method = sample.getClass().getDeclaredMethod(name);
    manager.beforeTestMethod(sample, method);
    Throwable failure = null;
    try {
      body.run();
    } catch (Throwable thrown) {
      failure = thrown;
      throw thrown;
    } finally {
      manager.afterTestMethod(sample, method, failure);
    }
  }
}
