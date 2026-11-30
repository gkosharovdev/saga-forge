/**
 * Runs a Spring Boot application's sagas in a context test with no database or broker ({@code
 * specs/020-spring-context-tests}): {@link
 * io.github.gkosharovdev.sagaforge.spring.test.AutoConfigureSagaForgeTest} or {@link
 * io.github.gkosharovdev.sagaforge.spring.test.SagaForgeTestMode#initializer()} replaces Saga
 * Forge's storage, transport and, when the application has none, transaction manager with in-memory
 * ones that deliver synchronously, and gives the test a {@code SagaFixture} over the context's
 * runtime. Test scope only.
 */
package io.github.gkosharovdev.sagaforge.spring.test;
