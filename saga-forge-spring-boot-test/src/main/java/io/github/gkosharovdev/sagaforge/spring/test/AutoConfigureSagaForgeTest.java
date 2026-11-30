package io.github.gkosharovdev.sagaforge.spring.test;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Switches the Saga Forge test mode on for a Spring test: Saga Forge keeps its instances, context
 * values and messages in memory, delivers synchronously after the application's transaction
 * commits, and offers a {@link io.github.gkosharovdev.sagaforge.test.SagaFixture SagaFixture} bean.
 * Saga Forge's state is reset before every test method, so tests that share a cached context stay
 * independent.
 *
 * <pre>{@code
 * @SpringBootTest
 * @AutoConfigureSagaForgeTest
 * class OrderTest {
 *
 *   @Autowired OrderPlacement placement;
 *   @Autowired SagaFixture sagas;
 *
 *   @Test
 *   void completes() {
 *     sagas.whenInvoking(() -> placement.place("order-1"))
 *         .instance(OrderProcessingSaga.class, "order-1")
 *         .expectStatus(SagaStatus.COMPLETED);
 *   }
 * }
 * }</pre>
 *
 * <p>Outside the Spring TestContext framework, start the context with {@link
 * SagaForgeTestMode#initializer()} instead.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
public @interface AutoConfigureSagaForgeTest {}
