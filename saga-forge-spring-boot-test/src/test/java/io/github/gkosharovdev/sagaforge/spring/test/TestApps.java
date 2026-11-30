package io.github.gkosharovdev.sagaforge.spring.test;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts the test applications with the programmatic switch ({@code SpringExtension} cannot run in
 * this repository, G-008-04). The JDBC data source and Spring Modulith's registry are excluded: the
 * test mode needs neither.
 */
final class TestApps {

  static final String NO_DATA_SOURCE =
      "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration";

  static final String NO_MODULITH =
      "org.springframework.modulith.events.config.EventPublicationAutoConfiguration,"
          + "org.springframework.modulith.events.config.EventExternalizationAutoConfiguration";

  private TestApps() {}

  /** Starts {@code sources} in test mode with no data source. */
  static ConfigurableApplicationContext run(Class<?>[] sources, String... properties) {
    return builder(sources).properties(properties).run();
  }

  static ConfigurableApplicationContext run(Class<?> source, String... properties) {
    return run(new Class<?>[] {source}, properties);
  }

  /** A builder in test mode, with no data source and no Modulith registry. */
  static SpringApplicationBuilder builder(Class<?>... sources) {
    return plain(sources).initializers(SagaForgeTestMode.initializer());
  }

  /** A builder without the test mode. */
  static SpringApplicationBuilder plain(Class<?>... sources) {
    return new SpringApplicationBuilder(sources)
        .web(WebApplicationType.NONE)
        .properties("spring.autoconfigure.exclude=" + NO_DATA_SOURCE + "," + NO_MODULITH);
  }
}
