package io.github.gkosharovdev.sagaforge.spring.failure;

import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.util.ClassUtils;

/**
 * The application's failure classification ({@code specs/022-outbox-failure-policy}
 * contracts/starter-integration.md S1, S2): one {@link FailureClassifiers} bean, the type lists of
 * {@code saga-forge.failures.final-types} and {@code transient-types} first (when a type is
 * listed), then every {@link FailureClassifier} bean in {@code @Order} order, the Resilience4j
 * classifier last. The runtime and the in-memory transport both use it, so a step's retry and an
 * outbox command's relay classify alike. An application {@code FailureClassifiers} bean replaces
 * it.
 */
@AutoConfiguration(after = Resilience4jFailureConfiguration.class)
@ConditionalOnClass(FailureClassifiers.class)
@EnableConfigurationProperties(SagaForgeProperties.class)
public class SagaForgeFailureConfiguration {

  @Bean
  @ConditionalOnMissingBean
  public FailureClassifiers sagaForgeFailureClassifiers(
      SagaForgeProperties properties, ObjectProvider<FailureClassifier> classifiers) {
    List<FailureClassifier> composed = new ArrayList<>();
    typeLists(properties.getFailures()).ifPresent(composed::add);
    classifiers.orderedStream().forEach(composed::add);
    return FailureClassifiers.of(composed);
  }

  private static java.util.Optional<ExceptionTypeClassifier> typeLists(
      SagaForgeProperties.Failures failures) {
    List<Class<? extends Throwable>> finalTypes =
        resolve("saga-forge.failures.final-types", failures.getFinalTypes());
    List<Class<? extends Throwable>> transientTypes =
        resolve("saga-forge.failures.transient-types", failures.getTransientTypes());
    if (finalTypes.isEmpty() && transientTypes.isEmpty()) {
      return java.util.Optional.empty();
    }
    for (Class<? extends Throwable> type : finalTypes) {
      if (transientTypes.contains(type)) {
        throw new SagaForgeConfigurationException(
            type.getName()
                + " is listed in both saga-forge.failures.final-types and"
                + " saga-forge.failures.transient-types.",
            "List each exception type in one of the two properties.");
      }
    }
    return java.util.Optional.of(
        ExceptionTypeClassifier.builder().finalOn(finalTypes).transientOn(transientTypes).build());
  }

  @SuppressWarnings("unchecked")
  private static List<Class<? extends Throwable>> resolve(String property, List<String> names) {
    List<Class<? extends Throwable>> types = new ArrayList<>();
    for (int index = 0; index < names.size(); index++) {
      String name = names.get(index);
      String entry = property + "[" + index + "]";
      Class<?> type;
      try {
        type = ClassUtils.forName(name.trim(), ClassUtils.getDefaultClassLoader());
      } catch (ClassNotFoundException | LinkageError | RuntimeException missing) {
        throw new SagaForgeConfigurationException(
            entry + " names " + name + ", which is not a class on the class path.",
            "Use the fully qualified class name of an exception type, such as"
                + " com.example.billing.InsufficientCredit.");
      }
      if (!Throwable.class.isAssignableFrom(type)) {
        throw new SagaForgeConfigurationException(
            entry + " names " + name + ", which is not a Throwable.", "List exception types only.");
      }
      if (Error.class.isAssignableFrom(type)) {
        throw new SagaForgeConfigurationException(
            entry + " names " + name + ", an Error; an Error is never retried nor classified.",
            "Remove the entry; list RuntimeException or checked exception types.");
      }
      types.add((Class<? extends Throwable>) type);
    }
    return types;
  }
}
