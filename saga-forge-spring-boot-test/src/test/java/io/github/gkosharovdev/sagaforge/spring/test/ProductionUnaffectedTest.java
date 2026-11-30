package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.spring.diagnostics.SagaForgeConfigurationFailureAnalyzer;
import io.github.gkosharovdev.sagaforge.spring.storage.SchemaInitializer;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.storage.postgres.PostgresStorageProvider;
import io.github.gkosharovdev.sagaforge.test.InMemorySagaInfrastructure;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import io.github.gkosharovdev.sagaforge.transport.inmemory.InMemoryTransport;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * {@code specs/020-spring-context-tests} T037 (SC-006, FR-004): with this module on the class path
 * and no switch, an application is wired exactly as without it, and no property can switch the test
 * mode on.
 */
class ProductionUnaffectedTest {

  @Test
  @DisplayName("without a DataSource and no switch, startup fails as in production")
  void noFallbackToMemory() {
    RuntimeException failure;
    try (ConfigurableApplicationContext ignored = TestApps.plain(OrderTestApp.class).run()) {
      throw new AssertionError("the context started");
    } catch (RuntimeException thrown) {
      failure = thrown;
    }

    FailureAnalysis analysis = new SagaForgeConfigurationFailureAnalyzer().analyze(failure);
    assertThat(analysis.getDescription()).contains("postgres").contains("DataSource");
    assertThat(analysis.getAction()).contains("spring.datasource");
  }

  @Test
  @DisplayName("no configuration property lies under saga-forge.test")
  void noSwitchProperty() throws IOException {
    List<String> metadata = new ArrayList<>();
    for (String name :
        List.of(
            "META-INF/spring-configuration-metadata.json",
            "META-INF/additional-spring-configuration-metadata.json")) {
      for (URL url : Collections.list(getClass().getClassLoader().getResources(name))) {
        try (InputStream in = url.openStream()) {
          String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
          if (json.contains("\"saga-forge.")) {
            metadata.add(json);
          }
        }
      }
    }

    assertThat(metadata).isNotEmpty();
    assertThat(metadata).noneMatch(json -> json.contains("\"saga-forge.test"));
  }

  @Test
  @Tag("container")
  @DisplayName("with Postgres and no switch, Postgres storage and the in-memory transport are used")
  void postgresWiring() {
    try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")) {
      postgres.start();
      try (ConfigurableApplicationContext context =
          new SpringApplicationBuilder(OrderTestApp.class)
              .web(org.springframework.boot.WebApplicationType.NONE)
              .properties(
                  "spring.datasource.url=" + postgres.getJdbcUrl(),
                  "spring.datasource.username=" + postgres.getUsername(),
                  "spring.datasource.password=" + postgres.getPassword(),
                  "saga-forge.storage.postgres.initialize-schema=always",
                  "spring.autoconfigure.exclude=" + TestApps.NO_MODULITH)
              .run()) {
        assertThat(context.getBean(StorageProvider.class))
            .isInstanceOf(PostgresStorageProvider.class);
        assertThat(context.getBeansOfType(SchemaInitializer.class)).hasSize(1);
        assertThat(context.getBeansOfType(InMemoryTransport.class)).hasSize(1);
        assertThat(context.getBeansOfType(InMemorySagaInfrastructure.class)).isEmpty();
        assertThat(context.getBeansOfType(SagaFixture.class)).isEmpty();
        assertThat(context.containsBean(SagaForgeTestMode.BEAN_NAME)).isFalse();
      }
    }
  }
}
