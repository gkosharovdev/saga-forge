package io.github.gkosharovdev.sagaforge.spring.runtime;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateLoader;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateSaver;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.model.MessageTypes;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.util.ClassUtils;

/**
 * Collects the classes the {@code SagaRuntime} is assembled from ({@code
 * specs/008-spring-boot-starter} FR-002, FR-004, research §1): sagas, aggregates and the hosts of
 * command handlers, loaders and savers, found in the application's auto-configuration packages and
 * {@code saga-forge.scan-packages}, among the application's beans, and from {@link
 * SagaModelContributor} beans. Events and commands are reached from signatures and are not
 * collected. Aggregates and command handlers are recognised in every vocabulary of the {@link
 * DomainTypes} ({@code specs/016-marker-spi-jmolecules}).
 */
public final class SagaModelCollector {

  private static final System.Logger LOGGER =
      System.getLogger("io.github.gkosharovdev.sagaforge.spring");

  private final ListableBeanFactory beanFactory;
  private final List<String> extraPackages;
  private final ObjectProvider<SagaModelContributor> contributors;
  private final DomainTypes domainTypes;

  /** A collector recognising Saga Forge's annotations only. */
  public SagaModelCollector(
      ListableBeanFactory beanFactory,
      List<String> extraPackages,
      ObjectProvider<SagaModelContributor> contributors) {
    this(beanFactory, extraPackages, contributors, DomainTypes.builtIn());
  }

  /**
   * @param domainTypes the vocabularies that mark aggregates and command handlers
   */
  public SagaModelCollector(
      ListableBeanFactory beanFactory,
      List<String> extraPackages,
      ObjectProvider<SagaModelContributor> contributors,
      DomainTypes domainTypes) {
    this.beanFactory = beanFactory;
    this.extraPackages = List.copyOf(extraPackages);
    this.contributors = contributors;
    this.domainTypes = domainTypes;
  }

  /**
   * @return the model: sagas, then handler/loader/saver hosts, then aggregates, each sorted by
   *     class name
   */
  public List<Class<?>> collect() {
    Set<Class<?>> found = new LinkedHashSet<>();
    Set<String> packages = new LinkedHashSet<>(extraPackages);
    if (AutoConfigurationPackages.has(beanFactory)) {
      packages.addAll(AutoConfigurationPackages.get(beanFactory));
    }
    packages.forEach(name -> found.addAll(scan(name)));
    for (String beanName : beanFactory.getBeanDefinitionNames()) {
      Class<?> type = beanFactory.getType(beanName, false);
      if (type != null && isModelBean(beanName, ClassUtils.getUserClass(type), packages)) {
        found.add(ClassUtils.getUserClass(type));
      }
    }
    contributors.orderedStream().forEach(contributor -> found.addAll(contributor.classes()));
    List<Class<?>> ordered = new ArrayList<>(found);
    ordered.sort(Comparator.comparingInt(this::rank).thenComparing(Class::getName));
    return List.copyOf(ordered);
  }

  /**
   * The message types the application's message stores read by stable name ({@code
   * specs/024-stable-message-names}): the commands and events reached from the {@linkplain
   * #collect() model}, plus every command and domain event in the scanned packages, or contributed,
   * that declares a name (an event no saga takes is still stored, and must still be read).
   *
   * @return the registry
   * @throws SagaForgeConfigurationException if two message types share a name (rule R36)
   */
  public MessageTypes collectMessageTypes() {
    Set<Class<?>> classes = new LinkedHashSet<>(collect());
    Set<String> packages = new LinkedHashSet<>(extraPackages);
    if (AutoConfigurationPackages.has(beanFactory)) {
      packages.addAll(AutoConfigurationPackages.get(beanFactory));
    }
    packages.forEach(name -> classes.addAll(scan(name, new NamedMessageFilter(classLoader()))));
    contributors.orderedStream().forEach(contributor -> classes.addAll(contributor.classes()));
    try {
      return MessageTypes.of(domainTypes, classes);
    } catch (IllegalArgumentException duplicate) {
      throw new SagaForgeConfigurationException(
          "Saga Forge message types share a name: " + duplicate.getMessage(),
          "Give each command and event its own name with @Command(name = ...) or"
              + " @DomainEvent(name = ...).");
    }
  }

  private int rank(Class<?> type) {
    if (type.isAnnotationPresent(Saga.class)) {
      return 0;
    }
    return domainTypes.isAggregate(type) ? 2 : 1;
  }

  /**
   * Whether a bean's type belongs to the model. A type whose signatures name a class missing from
   * the class path (a {@link LinkageError} or {@link TypeNotPresentException} while it is
   * inspected) is not part of the model when it lies outside the scanned packages: typically a
   * library bean the application never calls (memory.md G-ADOPT-14). Inside them startup fails,
   * naming the class, as the package scan does.
   */
  private boolean isModelBean(String beanName, Class<?> type, Set<String> packages) {
    try {
      return isModelClass(type);
    } catch (LinkageError | TypeNotPresentException unresolvable) {
      if (inPackages(type, packages)) {
        throw new SagaForgeConfigurationException(
            "Saga model class "
                + type.getName()
                + " (bean '"
                + beanName
                + "') cannot be inspected: "
                + unresolvable,
            "Check the class and its dependencies, or exclude its package from"
                + " saga-forge.scan-packages.");
      }
      LOGGER.log(
          Level.DEBUG,
          () ->
              "saga.model.bean.skipped bean="
                  + beanName
                  + " type="
                  + type.getName()
                  + " cause="
                  + unresolvable);
      return false;
    }
  }

  private static boolean inPackages(Class<?> type, Set<String> packages) {
    String name = type.getName();
    return packages.stream().anyMatch(p -> name.startsWith(p + "."));
  }

  /**
   * Whether {@code type} belongs to the model: a saga, an aggregate, or the host of a command
   * handler, loader or saver.
   */
  boolean isModelClass(Class<?> type) {
    if (type.isAnnotationPresent(Saga.class) || domainTypes.isAggregate(type)) {
      return true;
    }
    for (var method : type.getDeclaredMethods()) {
      if (domainTypes.commandHandler(method).isPresent()
          || method.isAnnotationPresent(AggregateLoader.class)
          || method.isAnnotationPresent(AggregateSaver.class)) {
        return true;
      }
    }
    return false;
  }

  private List<Class<?>> scan(String basePackage) {
    ClassLoader loader = classLoader();
    return scan(basePackage, new SagaTypeFilter(), new DomainTypeFilter(loader));
  }

  private List<Class<?>> scan(String basePackage, TypeFilter... filters) {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false) {
          @Override
          protected boolean isCandidateComponent(
              org.springframework.beans.factory.annotation.AnnotatedBeanDefinition definition) {
            return definition.getMetadata().isIndependent();
          }
        };
    ClassLoader loader = classLoader();
    for (TypeFilter filter : filters) {
      scanner.addIncludeFilter(filter);
    }
    List<Class<?>> classes = new ArrayList<>();
    for (var candidate : scanner.findCandidateComponents(basePackage)) {
      try {
        classes.add(ClassUtils.forName(candidate.getBeanClassName(), loader));
      } catch (ClassNotFoundException | LinkageError e) {
        throw new SagaForgeConfigurationException(
            "Saga model class "
                + candidate.getBeanClassName()
                + " found in package "
                + basePackage
                + " cannot be loaded: "
                + e.getMessage(),
            "Check the class and its dependencies, or exclude its package from saga-forge.scan-packages.");
      }
    }
    return classes;
  }

  private ClassLoader classLoader() {
    return beanFactory instanceof org.springframework.beans.factory.config.ConfigurableBeanFactory c
            && c.getBeanClassLoader() != null
        ? c.getBeanClassLoader()
        : ClassUtils.getDefaultClassLoader();
  }

  /** Matches sagas and classes with loader or saver methods, from metadata only. */
  private static final class SagaTypeFilter implements TypeFilter {

    private static final List<String> METHOD_MARKERS =
        List.of(AggregateLoader.class.getName(), AggregateSaver.class.getName());

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
      AnnotationMetadata metadata = reader.getAnnotationMetadata();
      return metadata.hasAnnotation(Saga.class.getName())
          || METHOD_MARKERS.stream().anyMatch(metadata::hasAnnotatedMethods);
    }
  }

  /**
   * Matches aggregates and command handler hosts in every vocabulary, which metadata cannot tell (a
   * vocabulary may mark by interface): loads the class, without initialising it, and asks {@link
   * DomainTypes}. A class that cannot be loaded is not a candidate (memory.md G-016-01).
   */
  private final class DomainTypeFilter implements TypeFilter {

    private final ClassLoader loader;

    private DomainTypeFilter(ClassLoader loader) {
      this.loader = loader;
    }

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
      if (reader.getClassMetadata().isAnnotation() || reader.getClassMetadata().isInterface()) {
        return false;
      }
      try {
        return isModelClass(ClassUtils.forName(reader.getClassMetadata().getClassName(), loader));
      } catch (ClassNotFoundException | LinkageError unloadable) {
        return false;
      }
    }
  }

  /** Matches commands and domain events that declare a stable name (024), in every vocabulary. */
  private final class NamedMessageFilter implements TypeFilter {

    private final ClassLoader loader;

    private NamedMessageFilter(ClassLoader loader) {
      this.loader = loader;
    }

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
      if (reader.getClassMetadata().isAnnotation() || reader.getClassMetadata().isInterface()) {
        return false;
      }
      try {
        Class<?> type = ClassUtils.forName(reader.getClassMetadata().getClassName(), loader);
        return (domainTypes.isCommand(type) || domainTypes.isDomainEvent(type))
            && domainTypes.declaredMessageName(type).isPresent();
      } catch (ClassNotFoundException | LinkageError unloadable) {
        return false;
      }
    }
  }
}
