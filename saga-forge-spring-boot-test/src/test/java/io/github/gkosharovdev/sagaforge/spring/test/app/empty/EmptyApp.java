package io.github.gkosharovdev.sagaforge.spring.test.app.empty;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;

/**
 * An application whose package holds nothing else, so that package scanning finds no saga; tests
 * add their model through a {@code SagaModelContributor} and their beans through configurations.
 */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class EmptyApp {}
