package io.github.gkosharovdev.sagaforge.core.scanner;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateLoader;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateSaver;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.DeadlineExpired;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.compensation.CompensationTrigger;
import io.github.gkosharovdev.sagaforge.core.lifecycle.SagaContext;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainRole;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.model.MessageTypes;
import io.github.gkosharovdev.sagaforge.core.spi.model.TypeNames;
import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Reflection-based implementation of {@link AnnotationScanner} that validates all annotation rules
 * for {@code @Saga}-annotated classes, and with {@code validateAll} a whole model of sagas,
 * handlers, loaders, savers, aggregates, events, and commands, in a single pass.
 *
 * <p>Validation is split into focused methods, each responsible for one rule group. {@code @Saga}
 * class rules ({@code validate} and {@code validateAll}):
 *
 * <ul>
 *   <li>{@code validateClassLevel} — R1: @Saga present, class is concrete; R35: a declared
 *       {@code @Saga(name)} is a valid name (024)
 *   <li>{@code validateSagaMetadataField} — R32: at most one SagaMetadata field (019)
 *   <li>{@code validateSagaIdField} — R2: exactly one @SagaId field of type String
 *   <li>{@code validateSagaContextField} — at most one field of type {@code SagaContext} (optional)
 *   <li>{@code validateCommandGatewayField} — at most one field of type {@code CommandGateway}
 *       (optional)
 *   <li>{@code validateSagaSteps} — R5: @SagaStep parameter rules (task 4.3)
 *   <li>{@code validateStepReturnTypes} — every @SagaStep method returns {@code void}
 *   <li>{@code validateUniqueStepEventTypes} — no two @SagaStep methods react to the same event
 *       type
 *   <li>{@code validateNoCommandHandlers} — a @Saga class declares no @CommandHandler method
 *   <li>{@code validateLifecycle} — R3: @StartSaga/@EndSaga cardinality and co-occurrence (task
 *       4.3)
 *   <li>{@code validateCompensation} — R6: @SagaCompensation.forStep validity (task 4.4)
 *   <li>{@code validateStartCompensation} — R20: @StartCompensation placement (006)
 *   <li>{@code validateCompensationShape} — R21: compensation method shape (006)
 *   <li>{@code validateCompensationTargets} — R22: one compensation per step, none for a trigger
 *       step (006)
 *   <li>{@code validateRetryPolicies} — R19: every @SagaStep.retry policy is valid
 *       (specs/005-step-retry, Property 29)
 *   <li>{@code DeadlineRules} — R24 to R29: @StartDeadline and @DeadlineExpired
 *       (specs/017-saga-deadlines, Properties 40 and 41)
 * </ul>
 *
 * Handler, loader, and saver host rules ({@code validateAll} only):
 *
 * <ul>
 *   <li>{@code validateCommandHandlerParameters} — each @CommandHandler method or constructor
 *       declares exactly one @Command-typed parameter
 *   <li>{@code validateLoaders} — each @AggregateLoader takes one parameter and returns
 *       an @Aggregate type
 *   <li>{@code validateSavers} — each @AggregateSaver takes exactly one @Aggregate-typed parameter
 * </ul>
 *
 * Identifier rules for @Aggregate, @DomainEvent, and @Command types, passed in or reached from a
 * signature ({@code validateAll} only):
 *
 * <ul>
 *   <li>{@code validateIdentifierFields} — exactly one @AggregateIdentifier field on
 *       each @Aggregate and {@code @DomainEvent} type, at most one on each @Command type
 *   <li>{@code validateEventAggregate} — @DomainEvent.aggregate names an @Aggregate class
 *   <li>{@code validateMessageName} — R35: a declared command or event name is a valid name
 *       (specs/024-stable-message-names)
 * </ul>
 *
 * Model rules across all hosts ({@code validateAll} only, reported as model errors):
 *
 * <ul>
 *   <li>{@code validateUniqueCommandHandlers} — one @CommandHandler per @Command type
 *   <li>{@code validateOutboxCommands} — a passed-in @Command(delivery = OUTBOX) type has a handler
 *       (R23)
 *   <li>{@code validateCommandRetry} — a passed-in @Command's retry budget is one valid policy on
 *       an outbox command (R34)
 *   <li>{@code validateUniqueAggregateMembers} — one @AggregateLoader and one @AggregateSaver per
 *       aggregate
 *   <li>{@code validateInstanceHandlerCommandIdentifiers} — a command handled by an @Aggregate
 *       instance method declares an @AggregateIdentifier field
 *   <li>{@code DomainTypeRules} — R30: the enabled vocabularies agree on each type's role and
 *       identifiers; R31: each event and command of another vocabulary concerns a known aggregate
 *       (specs/016-marker-spi-jmolecules)
 *   <li>{@code validateUniqueNames} — R36: no two commands or events, and no two sagas, share a
 *       stable name (specs/024-stable-message-names)
 * </ul>
 *
 * <p>Domain markers ({@code @Aggregate}, {@code @AggregateIdentifier}, {@code @DomainEvent},
 * {@code @Command}, {@code @CommandHandler}) are read through {@link DomainTypes}, so another
 * vocabulary (jMolecules, an application's own) counts wherever the rules above name one. With Saga
 * Forge's annotations only, every error text reads as it always has.
 */
public class ReflectiveAnnotationScanner implements AnnotationScanner {

  private final DomainTypes domainTypes;
  private final DomainTypeRules domainTypeRules;

  /** A scanner recognising Saga Forge's own domain annotations only. */
  public ReflectiveAnnotationScanner() {
    this(DomainTypes.builtIn());
  }

  /**
   * A scanner recognising the domain markers of every vocabulary in {@code domainTypes}.
   *
   * @param domainTypes the enabled vocabularies
   * @throws IllegalArgumentException if {@code domainTypes} is null
   */
  public ReflectiveAnnotationScanner(DomainTypes domainTypes) {
    if (domainTypes == null) {
      throw new IllegalArgumentException("domainTypes must not be null");
    }
    this.domainTypes = domainTypes;
    this.domainTypeRules = new DomainTypeRules(domainTypes);
  }

  @Override
  public SagaValidationResult validate(Class<?> sagaClass) {
    if (sagaClass == null) {
      throw new IllegalArgumentException("sagaClass must not be null");
    }

    List<String> errors = new ArrayList<>();

    validateClassLevel(sagaClass, errors);
    validateSagaIdField(sagaClass, errors);
    validateSagaContextField(sagaClass, errors);
    validateCommandGatewayField(sagaClass, errors);
    validateSagaMetadataField(sagaClass, errors);
    Map<String, Method> stepMethods = validateSagaSteps(sagaClass, errors);
    validateStepReturnTypes(sagaClass, stepMethods, errors);
    validateUniqueStepEventTypes(sagaClass, stepMethods, errors);
    validateNoCommandHandlers(sagaClass, errors);
    validateLifecycle(sagaClass, errors);
    validateCompensation(sagaClass, stepMethods, errors);
    validateRetryPolicies(sagaClass, stepMethods, errors);
    validateStartCompensation(sagaClass, errors);
    validateCompensationShape(sagaClass, errors);
    validateCompensationTargets(sagaClass, stepMethods, errors);
    DeadlineRules.validate(sagaClass, stepMethods, errors);

    return new SagaValidationResult(sagaClass, errors);
  }

  /**
   * At most one field of type {@link CommandGateway}. The field is optional (zero is valid) and is
   * recognized by its declared type only, with no marker annotation.
   */
  private void validateCommandGatewayField(Class<?> sagaClass, List<String> errors) {
    int count = 0;
    for (Field field : sagaClass.getDeclaredFields()) {
      if (field.getType().equals(CommandGateway.class)) {
        count++;
      }
    }

    if (count > 1) {
      errors.add(
          "@Saga class "
              + sagaClass.getSimpleName()
              + " must declare at most one CommandGateway field, found "
              + count);
    }
  }

  /**
   * R32: at most one field of type {@link SagaMetadata} ({@code specs/019-process-metadata}). The
   * field is optional and recognized by its declared type only, like the {@code CommandGateway}.
   */
  private void validateSagaMetadataField(Class<?> sagaClass, List<String> errors) {
    int count = 0;
    for (Field field : sagaClass.getDeclaredFields()) {
      if (field.getType().equals(SagaMetadata.class)) {
        count++;
      }
    }
    if (count > 1) {
      errors.add(
          "@Saga class "
              + sagaClass.getSimpleName()
              + " must declare at most one SagaMetadata field, found "
              + count);
    }
  }

  /**
   * Every {@code @SagaStep} method returns {@code void}; commands are dispatched through the {@link
   * CommandGateway} instead (002 FR-006).
   */
  private void validateStepReturnTypes(
      Class<?> sagaClass, Map<String, Method> stepMethods, List<String> errors) {
    String className = sagaClass.getSimpleName();
    for (Method method : sortedByName(stepMethods.values())) {
      if (method.getReturnType() != void.class) {
        errors.add(
            "@SagaStep method "
                + method.getName()
                + " in "
                + className
                + " must return void; dispatch commands through the CommandGateway instead");
      }
    }
  }

  /**
   * No two {@code @SagaStep} methods react to the same event type (002 FR-001). Only steps with
   * exactly one parameter are considered; other parameter shapes are reported by {@code
   * validateSagaSteps}. One error is reported per duplicated event type, ordered by the type's
   * simple name, and the offending method names are listed in ascending lexicographic order so the
   * message is deterministic.
   */
  private void validateUniqueStepEventTypes(
      Class<?> sagaClass, Map<String, Method> stepMethods, List<String> errors) {
    Map<Class<?>, List<String>> methodsByEventType =
        new TreeMap<>(
            Comparator.comparing((Class<?> type) -> type.getSimpleName())
                .thenComparing(Class::getName));
    for (Method method : stepMethods.values()) {
      if (method.getParameterCount() == 1 && !method.isAnnotationPresent(DeadlineExpired.class)) {
        methodsByEventType
            .computeIfAbsent(method.getParameterTypes()[0], type -> new ArrayList<>())
            .add(method.getName());
      }
    }

    for (Map.Entry<Class<?>, List<String>> entry : methodsByEventType.entrySet()) {
      List<String> methodNames = entry.getValue();
      if (methodNames.size() > 1) {
        Collections.sort(methodNames);
        errors.add(
            "@Saga class "
                + sagaClass.getSimpleName()
                + " has more than one @SagaStep reacting to "
                + entry.getKey().getSimpleName()
                + ": "
                + String.join(", ", methodNames));
      }
    }
  }

  /**
   * A {@code @Saga} class declares no {@code @CommandHandler} method (002 FR-010); handlers live on
   * aggregates or services.
   */
  private void validateNoCommandHandlers(Class<?> sagaClass, List<String> errors) {
    String className = sagaClass.getSimpleName();
    for (Method method : sortedByName(List.of(sagaClass.getDeclaredMethods()))) {
      if (domainTypes.commandHandler(method).isPresent()) {
        errors.add(
            "@Saga class "
                + className
                + " must not declare "
                + domainTypeRules.commandHandlerMarker(method)
                + " method "
                + method.getName());
      }
    }
  }

  private static List<Method> sortedByName(Collection<Method> methods) {
    List<Method> sorted = new ArrayList<>(methods);
    sorted.sort(Comparator.comparing(Method::getName));
    return sorted;
  }

  /**
   * {@inheritDoc}
   *
   * <p>The classes validated are the passed-in classes followed, in discovery order, by the
   * {@code @Aggregate}, {@code @DomainEvent}, and {@code @Command} types reached from their
   * signatures: {@code @SagaStep} parameters of {@code @Saga} classes, {@code @Command} parameters
   * of {@code @CommandHandler} methods and constructors, {@code @AggregateLoader} return types, and
   * {@code @AggregateSaver} parameters. Each class is validated once. Reached types get only the
   * identifier rules; their own signatures are not followed. {@code @DomainEvent.aggregate()} is
   * checked but not followed, since it is not a signature.
   *
   * <p>Result emission: every passed-in {@code @Saga} class and every passed-in handler, loader, or
   * saver host gets a {@link SagaValidationResult}, even when valid. An {@code @Aggregate},
   * {@code @DomainEvent}, or {@code @Command} type that is not such a host gets a result only when
   * it has errors.
   */
  @Override
  public ValidationReport validateAll(Collection<Class<?>> classes) {
    Set<Class<?>> passedIn = distinctClasses(classes);
    List<Class<?>> hosts = new ArrayList<>();
    Set<Class<?>> toValidate = new LinkedHashSet<>(passedIn);
    for (Class<?> type : passedIn) {
      if (isHost(type)) {
        hosts.add(type);
      }
      toValidate.addAll(reachedTypes(type));
    }

    List<SagaValidationResult> classResults = new ArrayList<>();
    for (Class<?> type : toValidate) {
      SagaValidationResult result = validateInModel(type, passedIn.contains(type));
      if (result != null) {
        classResults.add(result);
      }
    }

    List<String> modelErrors = new ArrayList<>();
    validateUniqueCommandHandlers(hosts, modelErrors);
    validateUniqueAggregateMembers(hosts, AggregateLoader.class, modelErrors);
    validateUniqueAggregateMembers(hosts, AggregateSaver.class, modelErrors);
    validateInstanceHandlerCommandIdentifiers(hosts, modelErrors);
    validateOutboxCommands(passedIn, hosts, modelErrors);
    validateCommandRetry(passedIn, modelErrors);
    domainTypeRules.validateVocabularies(toValidate, aggregatesOf(toValidate), modelErrors);
    validateUniqueNames(passedIn, toValidate, modelErrors);

    return new ValidationReport(classResults, modelErrors);
  }

  /**
   * R35 ({@code specs/024-stable-message-names}): the name a command or domain event type declares
   * is 1 to 255 characters without whitespace or control characters.
   */
  private void validateMessageName(Class<?> type, List<String> errors) {
    domainTypes
        .declaredMessageName(type)
        .ifPresent(
            name ->
                TypeNames.violation(name)
                    .ifPresent(
                        violation ->
                            errors.add(
                                domainTypes.displayName(type)
                                    + " declares an invalid name '"
                                    + name
                                    + "' (R35): "
                                    + violation)));
  }

  /**
   * R36 ({@code specs/024-stable-message-names}): the commands and events of the model have
   * distinct stable names, and so have its sagas; a type without a declared name counts with its
   * class name.
   */
  private void validateUniqueNames(
      Set<Class<?>> passedIn, Set<Class<?>> validated, List<String> modelErrors) {
    List<Class<?>> messages =
        validated.stream()
            .filter(type -> domainTypes.isCommand(type) || domainTypes.isDomainEvent(type))
            .toList();
    modelErrors.addAll(MessageTypes.duplicates(domainTypes, messages));
    Map<String, List<String>> sagasByName = new TreeMap<>();
    passedIn.stream()
        .filter(type -> type.isAnnotationPresent(Saga.class))
        .forEach(
            saga ->
                sagasByName
                    .computeIfAbsent(TypeNames.ofSaga(saga), name -> new ArrayList<>())
                    .add(saga.getName()));
    sagasByName.forEach(
        (name, sagas) -> {
          if (sagas.size() > 1) {
            modelErrors.add(
                "Sagas "
                    + String.join(" and ", sagas.stream().sorted().toList())
                    + " share the name '"
                    + name
                    + "' (R36); give each saga a unique name");
          }
        });
  }

  /** The model's aggregates: validated types and hosts with the aggregate role. */
  private List<Class<?>> aggregatesOf(Set<Class<?>> types) {
    return types.stream().filter(domainTypes::isAggregate).toList();
  }

  private static Set<Class<?>> distinctClasses(Collection<Class<?>> classes) {
    if (classes == null) {
      throw new IllegalArgumentException("classes must not be null");
    }
    Set<Class<?>> distinct = new LinkedHashSet<>();
    for (Class<?> type : classes) {
      if (type == null) {
        throw new IllegalArgumentException("classes must not contain null elements");
      }
      distinct.add(type);
    }
    return distinct;
  }

  /**
   * Validates one class of the model. Returns {@code null} when the class gets no result (see
   * {@link #validateAll}).
   */
  private SagaValidationResult validateInModel(Class<?> type, boolean passedIn) {
    if (passedIn && type.isAnnotationPresent(Saga.class)) {
      return validate(type);
    }

    boolean host = passedIn && isHost(type);
    List<String> errors = new ArrayList<>();
    if (host) {
      validateCommandHandlerParameters(type, errors);
      validateLoaders(type, errors);
      validateSavers(type, errors);
    }
    domainTypeRules.validateIdentifiers(type, errors);
    domainTypeRules.validateEventAggregate(type, errors);
    validateMessageName(type, errors);

    return host || !errors.isEmpty() ? new SagaValidationResult(type, errors) : null;
  }

  /**
   * A host is a non-{@code @Saga} class declaring a {@code @CommandHandler} method or constructor,
   * an {@code @AggregateLoader}, or an {@code @AggregateSaver}.
   */
  private boolean isHost(Class<?> type) {
    if (type.isAnnotationPresent(Saga.class)) {
      return false;
    }
    return !handlerMembers(type).isEmpty()
        || !annotatedMethods(type, AggregateLoader.class).isEmpty()
        || !annotatedMethods(type, AggregateSaver.class).isEmpty();
  }

  /**
   * The {@code @Aggregate}, {@code @DomainEvent}, and {@code @Command} types named by the step,
   * handler, loader, and saver signatures of {@code type}, in declaration-name order.
   */
  private Set<Class<?>> reachedTypes(Class<?> type) {
    Set<Class<?>> reached = new LinkedHashSet<>();
    if (type.isAnnotationPresent(Saga.class)) {
      for (Method step : annotatedMethods(type, SagaStep.class)) {
        addIfModelType(reached, step.getParameterTypes());
      }
      return reached;
    }
    for (Executable handler : handlerMembers(type)) {
      addIfModelType(reached, handler.getParameterTypes());
    }
    for (Method loader : annotatedMethods(type, AggregateLoader.class)) {
      addIfModelType(reached, loader.getReturnType());
    }
    for (Method saver : annotatedMethods(type, AggregateSaver.class)) {
      addIfModelType(reached, saver.getParameterTypes());
    }
    return reached;
  }

  private void addIfModelType(Set<Class<?>> reached, Class<?>... candidates) {
    for (Class<?> candidate : candidates) {
      if (!domainTypes.markers(candidate).isEmpty()) {
        reached.add(candidate);
      }
    }
  }

  /**
   * Every {@code @CommandHandler} method or constructor declares exactly one {@code @Command}-typed
   * parameter; other parameters are permitted (002 FR-009).
   */
  private void validateCommandHandlerParameters(Class<?> type, List<String> errors) {
    for (Executable handler : handlerMembers(type)) {
      int commandCount = commandParameters(handler).size();
      if (commandCount != 1) {
        errors.add(
            domainTypeRules.commandHandlerMarker(handler)
                + " method "
                + memberName(handler)
                + " in "
                + type.getSimpleName()
                + " must declare exactly one "
                + domainTypeRules.marked(DomainRole.COMMAND, "", "", " parameter")
                + ", found "
                + commandCount);
      }
      int metadataCount = 0;
      for (Class<?> parameterType : handler.getParameterTypes()) {
        if (parameterType.equals(SagaMetadata.class)) {
          metadataCount++;
        }
      }
      if (metadataCount > 1) {
        // R33 (specs/019-process-metadata)
        errors.add(
            domainTypeRules.commandHandlerMarker(handler)
                + " method "
                + memberName(handler)
                + " in "
                + type.getSimpleName()
                + " must declare at most one SagaMetadata parameter, found "
                + metadataCount);
      }
    }
  }

  /**
   * Every {@code @AggregateLoader} method takes exactly one parameter and returns an
   * {@code @Aggregate} type (002 FR-013). One error per malformed method.
   */
  private void validateLoaders(Class<?> type, List<String> errors) {
    for (Method loader : annotatedMethods(type, AggregateLoader.class)) {
      if (!isWellFormedLoader(loader)) {
        errors.add(
            "@AggregateLoader method "
                + loader.getName()
                + " in "
                + type.getSimpleName()
                + " must take exactly one parameter and return "
                + domainTypeRules.marked(DomainRole.AGGREGATE, "an ", "an ", " type"));
      }
    }
  }

  /**
   * Every {@code @AggregateSaver} method takes exactly one {@code @Aggregate}-typed parameter (002
   * FR-013). One error per malformed method.
   */
  private void validateSavers(Class<?> type, List<String> errors) {
    for (Method saver : annotatedMethods(type, AggregateSaver.class)) {
      if (!isWellFormedSaver(saver)) {
        errors.add(
            "@AggregateSaver method "
                + saver.getName()
                + " in "
                + type.getSimpleName()
                + " must take exactly one "
                + domainTypeRules.marked(DomainRole.AGGREGATE, "", "", "-typed parameter"));
      }
    }
  }

  /**
   * Model rule: no {@code @Command} type is handled by more than one {@code @CommandHandler} across
   * the hosts (002 FR-011). Only handlers with exactly one {@code @Command} parameter take part;
   * others are reported by {@code validateCommandHandlerParameters}.
   */
  /**
   * Model rule R23: each {@code @Command(delivery = OUTBOX)} type among the passed-in classes is
   * handled by a {@code @CommandHandler} of a passed-in host ({@code specs/007-in-memory-transport}
   * FR-010). A outbox command would otherwise fail only at delivery, after its sender committed.
   * Types in simple-name order.
   */
  private void validateOutboxCommands(
      Set<Class<?>> passedIn, List<Class<?>> hosts, List<String> modelErrors) {
    Set<Class<?>> handled = new HashSet<>();
    for (Class<?> host : hosts) {
      for (Executable handler : handlerMembers(host)) {
        handled.addAll(commandParameters(handler));
      }
    }
    passedIn.stream()
        .filter(
            type ->
                domainTypes.isCommand(type) && domainTypes.delivery(type) == CommandDelivery.OUTBOX)
        .filter(type -> !handled.contains(type))
        .sorted(Comparator.comparing(Class::getSimpleName))
        .forEach(
            type ->
                modelErrors.add(
                    "Command "
                        + type.getSimpleName()
                        + " is delivered through the outbox but has no "
                        + domainTypeRules.commandHandlerLabel()));
  }

  /**
   * Model rule R34 ({@code specs/022-outbox-failure-policy}): a {@code @Command}'s {@code retry}
   * holds at most one policy, only on an outbox command, and that policy passes R19's value checks.
   * The total-backoff check does not apply: the transport stores waits as due times. Types in
   * simple-name order.
   */
  private void validateCommandRetry(Set<Class<?>> passedIn, List<String> modelErrors) {
    passedIn.stream()
        .sorted(Comparator.comparing(Class::getSimpleName))
        .forEach(
            type -> {
              List<RetryPolicy> retry = domainTypes.commandRetry(type);
              if (retry.isEmpty()) {
                return;
              }
              String prefix =
                  "Command " + type.getSimpleName() + " has an invalid retry budget (R34): ";
              if (retry.size() > 1) {
                modelErrors.add(
                    prefix + "retry holds at most one @RetryPolicy, found " + retry.size());
                return;
              }
              if (domainTypes.delivery(type) != CommandDelivery.OUTBOX) {
                modelErrors.add(
                    prefix + "retry is allowed only for outbox commands (delivery = OUTBOX)");
                return;
              }
              List<String> violations = new ArrayList<>(retryPolicyViolations(retry.get(0)));
              // R19's "keep its default when maxAttempts is 1" checks guard a step's in-process
              // wait;
              // a command's unused backoff is harmless, so only the value checks apply.
              violations.removeIf(violation -> violation.contains("keep its default"));
              violations.forEach(violation -> modelErrors.add(prefix + violation));
            });
  }

  private void validateUniqueCommandHandlers(List<Class<?>> hosts, List<String> modelErrors) {
    Map<Class<?>, List<String>> handlersByCommand = bySimpleName();
    for (Class<?> host : hosts) {
      for (Executable handler : handlerMembers(host)) {
        List<Class<?>> commands = commandParameters(handler);
        if (commands.size() == 1) {
          handlersByCommand
              .computeIfAbsent(commands.get(0), key -> new ArrayList<>())
              .add(host.getSimpleName() + "." + memberName(handler));
        }
      }
    }
    reportDuplicates(
        handlersByCommand, "Command ", domainTypeRules.commandHandlerLabel(), modelErrors);
  }

  /**
   * Model rule: at most one {@code @AggregateLoader} (or {@code @AggregateSaver}) per aggregate
   * type (002 FR-014). Only well-formed members take part; malformed ones are reported per class.
   */
  private void validateUniqueAggregateMembers(
      List<Class<?>> hosts, Class<? extends Annotation> marker, List<String> modelErrors) {
    boolean loader = marker == AggregateLoader.class;
    Map<Class<?>, List<String>> membersByAggregate = bySimpleName();
    for (Class<?> host : hosts) {
      for (Method method : annotatedMethods(host, marker)) {
        if (loader ? isWellFormedLoader(method) : isWellFormedSaver(method)) {
          Class<?> aggregate = loader ? method.getReturnType() : method.getParameterTypes()[0];
          membersByAggregate
              .computeIfAbsent(aggregate, key -> new ArrayList<>())
              .add(host.getSimpleName() + "." + method.getName());
        }
      }
    }
    reportDuplicates(membersByAggregate, "Aggregate ", "@" + marker.getSimpleName(), modelErrors);
  }

  /**
   * Model rule: a command handled by an instance (non-static) method of an {@code @Aggregate}
   * declares an {@code @AggregateIdentifier} field, so the target aggregate can be loaded (002
   * FR-014). Commands with several identifiers are reported by {@code validateIdentifierFields}
   * instead.
   */
  private void validateInstanceHandlerCommandIdentifiers(
      List<Class<?>> hosts, List<String> modelErrors) {
    for (Class<?> host : hosts) {
      if (!domainTypes.isAggregate(host)) {
        continue;
      }
      for (Executable handler : handlerMembers(host)) {
        List<Class<?>> commands = commandParameters(handler);
        if (handler instanceof Method
            && !Modifier.isStatic(handler.getModifiers())
            && commands.size() == 1
            && domainTypeRules.identifierCount(commands.get(0)) == 0) {
          modelErrors.add(
              domainTypeRules.typeLabel(commands.get(0))
                  + " is handled by "
                  + domainTypeRules.aggregateMarker(host)
                  + " instance method "
                  + host.getSimpleName()
                  + "."
                  + handler.getName()
                  + " and must declare "
                  + DomainTypeRules.withArticle(domainTypes.describeIdentifier(commands.get(0))));
        }
      }
    }
  }

  private static Map<Class<?>, List<String>> bySimpleName() {
    return new TreeMap<>(
        Comparator.comparing((Class<?> type) -> type.getSimpleName())
            .thenComparing(Class::getName));
  }

  /**
   * One error per key with more than one entry; entries are listed in ascending lexicographic order
   * of the full {@code "Class.member"} string.
   */
  private static void reportDuplicates(
      Map<Class<?>, List<String>> entriesByType,
      String typeLabel,
      String memberLabel,
      List<String> modelErrors) {
    for (Map.Entry<Class<?>, List<String>> entry : entriesByType.entrySet()) {
      List<String> members = entry.getValue();
      if (members.size() > 1) {
        Collections.sort(members);
        modelErrors.add(
            typeLabel
                + entry.getKey().getSimpleName()
                + " has more than one "
                + memberLabel
                + ": "
                + String.join(", ", members));
      }
    }
  }

  private boolean isWellFormedLoader(Method loader) {
    return loader.getParameterCount() == 1 && domainTypes.isAggregate(loader.getReturnType());
  }

  private boolean isWellFormedSaver(Method saver) {
    return saver.getParameterCount() == 1 && domainTypes.isAggregate(saver.getParameterTypes()[0]);
  }

  private List<Class<?>> commandParameters(Executable handler) {
    List<Class<?>> commands = new ArrayList<>();
    for (Class<?> parameterType : handler.getParameterTypes()) {
      if (domainTypes.isCommand(parameterType)) {
        commands.add(parameterType);
      }
    }
    return commands;
  }

  /**
   * The {@code @CommandHandler} methods and constructors declared by {@code type}, ordered by
   * {@link #memberName}.
   */
  private List<Executable> handlerMembers(Class<?> type) {
    List<Executable> handlers = new ArrayList<>();
    for (Constructor<?> constructor : type.getDeclaredConstructors()) {
      if (domainTypes.commandHandler(constructor).isPresent()) {
        handlers.add(constructor);
      }
    }
    for (Method method : type.getDeclaredMethods()) {
      if (domainTypes.commandHandler(method).isPresent()) {
        handlers.add(method);
      }
    }
    handlers.sort(Comparator.comparing(ReflectiveAnnotationScanner::memberName));
    return handlers;
  }

  /** A method's name, or the declaring class's simple name for a constructor. */
  private static String memberName(Executable member) {
    return member instanceof Constructor<?>
        ? member.getDeclaringClass().getSimpleName()
        : member.getName();
  }

  private static List<Method> annotatedMethods(Class<?> type, Class<? extends Annotation> marker) {
    List<Method> methods = new ArrayList<>();
    for (Method method : type.getDeclaredMethods()) {
      if (method.isAnnotationPresent(marker)) {
        methods.add(method);
      }
    }
    return sortedByName(methods);
  }

  /** R1: Class must be annotated with @Saga and must be concrete (not interface/abstract). */
  private void validateClassLevel(Class<?> sagaClass, List<String> errors) {
    int modifiers = sagaClass.getModifiers();
    if (sagaClass.isInterface() || Modifier.isAbstract(modifiers)) {
      errors.add(
          "@Saga class "
              + sagaClass.getSimpleName()
              + " must be a concrete class, not an interface or abstract class");
    }
    Saga saga = sagaClass.getAnnotation(Saga.class);
    if (saga != null && !saga.name().isEmpty()) {
      TypeNames.violation(saga.name())
          .ifPresent(
              violation ->
                  errors.add(
                      "@Saga class "
                          + sagaClass.getSimpleName()
                          + " declares an invalid name '"
                          + saga.name()
                          + "' (R35): "
                          + violation));
    }
  }

  /** R2: Exactly one @SagaId field of type String. */
  private void validateSagaIdField(Class<?> sagaClass, List<String> errors) {
    Field[] declaredFields = sagaClass.getDeclaredFields();
    List<Field> sagaIdFields = new ArrayList<>();

    for (Field field : declaredFields) {
      if (field.isAnnotationPresent(SagaId.class)) {
        sagaIdFields.add(field);
      }
    }

    if (sagaIdFields.size() != 1) {
      errors.add(
          "@Saga class "
              + sagaClass.getSimpleName()
              + " must declare exactly one @SagaId field, found "
              + sagaIdFields.size());
    } else {
      Field sagaIdField = sagaIdFields.get(0);
      if (!sagaIdField.getType().equals(String.class)) {
        errors.add(
            "@SagaId field "
                + sagaIdField.getName()
                + " in "
                + sagaClass.getSimpleName()
                + " must be of type String");
      }
    }
  }

  /**
   * At most one field of type {@link SagaContext}. The field is optional (zero is valid) and is
   * recognized by its declared type only, with no marker annotation.
   */
  private void validateSagaContextField(Class<?> sagaClass, List<String> errors) {
    Field[] declaredFields = sagaClass.getDeclaredFields();
    List<Field> sagaContextFields = new ArrayList<>();

    for (Field field : declaredFields) {
      if (field.getType().equals(SagaContext.class)) {
        sagaContextFields.add(field);
      }
    }

    if (sagaContextFields.size() > 1) {
      errors.add(
          "@Saga class "
              + sagaClass.getSimpleName()
              + " must declare at most one SagaContext field, found "
              + sagaContextFields.size());
    }
  }

  /**
   * R3: Lifecycle method cardinality and co-occurrence with @SagaStep. - Exactly one @StartSaga
   * method - At least one @EndSaga method - All @StartSaga/@EndSaga methods must also be annotated
   * with @SagaStep
   */
  private void validateLifecycle(Class<?> sagaClass, List<String> errors) {
    String className = sagaClass.getSimpleName();
    Method[] methods = sagaClass.getDeclaredMethods();

    List<Method> startMethods = new ArrayList<>();
    List<Method> endMethods = new ArrayList<>();

    for (Method method : methods) {
      if (method.isAnnotationPresent(StartSaga.class)) {
        startMethods.add(method);
      }
      if (method.isAnnotationPresent(EndSaga.class)) {
        endMethods.add(method);
      }
    }

    // Cardinality: exactly one @StartSaga
    if (startMethods.size() != 1) {
      errors.add(
          "@Saga class "
              + className
              + " must declare exactly one @StartSaga method, found "
              + startMethods.size());
    }

    // Cardinality: at least one @EndSaga
    if (endMethods.isEmpty()) {
      errors.add(
          "@Saga class " + className + " must declare at least one @EndSaga method, found 0");
    }

    // Co-occurrence: @StartSaga must also have @SagaStep
    for (Method method : startMethods) {
      if (!method.isAnnotationPresent(SagaStep.class)) {
        errors.add(
            "Method "
                + method.getName()
                + " in "
                + className
                + " is annotated with @StartSaga but missing @SagaStep");
      }
    }

    // Co-occurrence: @EndSaga must also have @SagaStep
    for (Method method : endMethods) {
      if (!method.isAnnotationPresent(SagaStep.class)) {
        errors.add(
            "Method "
                + method.getName()
                + " in "
                + className
                + " is annotated with @EndSaga but missing @SagaStep");
      }
    }
  }

  /**
   * R5: Each @SagaStep method must accept exactly one @DomainEvent-annotated parameter. Returns a
   * map of step method names to Method objects for compensation validation.
   */
  private Map<String, Method> validateSagaSteps(Class<?> sagaClass, List<String> errors) {
    String className = sagaClass.getSimpleName();
    Method[] methods = sagaClass.getDeclaredMethods();
    Map<String, Method> stepMethods = new HashMap<>();

    for (Method method : methods) {
      if (!method.isAnnotationPresent(SagaStep.class)) {
        continue;
      }

      stepMethods.put(method.getName(), method);
      if (method.isAnnotationPresent(DeadlineExpired.class)) {
        continue; // a timeout step's shape is checked by DeadlineRules (R27)
      }

      int paramCount = method.getParameterCount();
      if (paramCount != 1) {
        errors.add(
            "@SagaStep method "
                + method.getName()
                + " in "
                + className
                + " must accept exactly one parameter, found "
                + paramCount);
        continue;
      }

      Class<?> paramType = method.getParameterTypes()[0];
      if (!domainTypes.isDomainEvent(paramType)) {
        errors.add(
            "@SagaStep method "
                + method.getName()
                + " parameter type "
                + paramType.getSimpleName()
                + " must be "
                + domainTypeRules.marked(DomainRole.DOMAIN_EVENT, "annotated with ", "a ", ""));
      }
      if (method.getAnnotation(SagaStep.class).associationProperty().isBlank()) {
        errors.add(
            "@SagaStep method "
                + method.getName()
                + " in "
                + className
                + " must declare an associationProperty");
      }
    }

    return stepMethods;
  }

  /**
   * R19 (Property 29): each @SagaStep's {@code retry} policy is valid. One error per violated rule,
   * steps in method-name order, rules in attribute-declaration order.
   */
  private void validateRetryPolicies(
      Class<?> sagaClass, Map<String, Method> stepMethods, List<String> errors) {
    String className = sagaClass.getSimpleName();
    stepMethods.keySet().stream()
        .sorted()
        .forEach(
            name -> {
              RetryPolicy policy = stepMethods.get(name).getAnnotation(SagaStep.class).retry();
              String prefix =
                  "@SagaStep method "
                      + name
                      + " in "
                      + className
                      + " has an invalid retry policy: ";
              retryPolicyViolations(policy).forEach(violation -> errors.add(prefix + violation));
            });
  }

  /** The R19 violations of {@code policy}, each as "{attribute} {reason}". */
  static List<String> retryPolicyViolations(RetryPolicy policy) {
    List<String> violations = new ArrayList<>();
    if (policy.maxAttempts() < 1) {
      violations.add("maxAttempts must be at least 1, found " + policy.maxAttempts());
    }
    if (policy.initialBackoffMillis() < 0) {
      violations.add(
          "initialBackoffMillis must not be negative, found " + policy.initialBackoffMillis());
    }
    if (!Double.isFinite(policy.multiplier()) || policy.multiplier() < 1.0) {
      violations.add(
          "multiplier must be a finite number of at least 1.0, found " + policy.multiplier());
    }
    if (policy.maxBackoffMillis() != 0
        && policy.maxBackoffMillis() < policy.initialBackoffMillis()) {
      violations.add(
          "maxBackoffMillis must be 0 or at least initialBackoffMillis "
              + policy.initialBackoffMillis()
              + ", found "
              + policy.maxBackoffMillis());
    } else if (policy.maxBackoffMillis() < 0) {
      violations.add("maxBackoffMillis must not be negative, found " + policy.maxBackoffMillis());
    }
    for (Class<? extends Throwable> type : policy.retryOn()) {
      if (Error.class.isAssignableFrom(type)) {
        violations.add("retryOn must not name Error type " + type.getSimpleName());
      }
    }
    if (policy.maxAttempts() == 1) {
      if (policy.initialBackoffMillis() != 0) {
        violations.add("initialBackoffMillis must keep its default when maxAttempts is 1");
      }
      if (policy.multiplier() != 1.0) {
        violations.add("multiplier must keep its default when maxAttempts is 1");
      }
      if (policy.maxBackoffMillis() != 0) {
        violations.add("maxBackoffMillis must keep its default when maxAttempts is 1");
      }
      if (policy.retryOn().length != 0) {
        violations.add("retryOn must keep its default when maxAttempts is 1");
      }
    }
    return violations;
  }

  /**
   * R20 ({@code specs/006-saga-compensation} FR-001a): every {@code @StartCompensation} method also
   * carries {@code @SagaStep} and carries neither {@code @StartSaga} nor {@code @EndSaga}. Methods
   * are visited in name order.
   */
  private void validateStartCompensation(Class<?> sagaClass, List<String> errors) {
    String className = sagaClass.getSimpleName();
    for (Method method : sortedByName(sagaClass.getDeclaredMethods())) {
      if (!method.isAnnotationPresent(StartCompensation.class)) {
        continue;
      }
      if (!method.isAnnotationPresent(SagaStep.class)) {
        errors.add(
            "Method "
                + method.getName()
                + " in "
                + className
                + " is annotated with @StartCompensation but missing @SagaStep");
      }
      if (method.isAnnotationPresent(StartSaga.class)) {
        errors.add(
            "@StartCompensation method "
                + method.getName()
                + " in "
                + className
                + " cannot also be annotated with @StartSaga");
      }
      if (method.isAnnotationPresent(EndSaga.class)) {
        errors.add(
            "@StartCompensation method "
                + method.getName()
                + " in "
                + className
                + " cannot also be annotated with @EndSaga");
      }
    }
  }

  /**
   * R21 ({@code specs/006-saga-compensation} FR-009, FR-010): every {@code @SagaCompensation}
   * method returns {@code void}, declares no parameter or exactly one {@link CompensationTrigger}
   * parameter, and is not a {@code @SagaStep}. Methods are visited in name order.
   */
  private void validateCompensationShape(Class<?> sagaClass, List<String> errors) {
    String className = sagaClass.getSimpleName();
    for (Method method : sortedByName(sagaClass.getDeclaredMethods())) {
      if (!method.isAnnotationPresent(SagaCompensation.class)) {
        continue;
      }
      String prefix = "@SagaCompensation method " + method.getName() + " in " + className;
      if (method.getReturnType() != void.class) {
        errors.add(prefix + " must return void");
      }
      Class<?>[] parameters = method.getParameterTypes();
      boolean wellFormed =
          parameters.length == 0
              || (parameters.length == 1 && parameters[0] == CompensationTrigger.class);
      if (!wellFormed) {
        errors.add(prefix + " must declare no parameter or one CompensationTrigger parameter");
      }
      if (method.isAnnotationPresent(SagaStep.class)) {
        errors.add(prefix + " cannot also be annotated with @SagaStep");
      }
    }
  }

  /**
   * R22 ({@code specs/006-saga-compensation} FR-008): at most one {@code @SagaCompensation} targets
   * a step, and none targets a {@code @StartCompensation} step. A {@code forStep} that names no
   * {@code @SagaStep} is R6's error and is skipped here. Steps are visited in name order; duplicate
   * method names are listed in ascending order.
   */
  private void validateCompensationTargets(
      Class<?> sagaClass, Map<String, Method> stepMethods, List<String> errors) {
    String className = sagaClass.getSimpleName();
    java.util.SortedMap<String, List<String>> byStep = new java.util.TreeMap<>();
    for (Method method : sortedByName(sagaClass.getDeclaredMethods())) {
      if (!method.isAnnotationPresent(SagaCompensation.class)) {
        continue;
      }
      String forStep = method.getAnnotation(SagaCompensation.class).forStep();
      if (stepMethods.containsKey(forStep)) {
        byStep.computeIfAbsent(forStep, step -> new ArrayList<>()).add(method.getName());
      }
    }
    byStep.forEach(
        (step, compensations) -> {
          if (compensations.size() > 1) {
            errors.add(
                "@SagaCompensation methods "
                    + String.join(", ", compensations)
                    + " in "
                    + className
                    + " both compensate step "
                    + step);
          }
          if (stepMethods.get(step).isAnnotationPresent(StartCompensation.class)) {
            for (String compensation : compensations) {
              errors.add(
                  "@SagaCompensation method "
                      + compensation
                      + " in "
                      + className
                      + " compensates step "
                      + step
                      + ", which is a @StartCompensation step");
            }
          }
        });
  }

  private static List<Method> sortedByName(Method[] methods) {
    return java.util.Arrays.stream(methods)
        .filter(method -> !method.isSynthetic() && !method.isBridge())
        .sorted(java.util.Comparator.comparing(Method::getName))
        .toList();
  }

  /** R6: Each @SagaCompensation.forStep must reference an existing @SagaStep method. */
  private void validateCompensation(
      Class<?> sagaClass, Map<String, Method> stepMethods, List<String> errors) {
    String className = sagaClass.getSimpleName();
    Method[] methods = sagaClass.getDeclaredMethods();

    for (Method method : methods) {
      if (!method.isAnnotationPresent(SagaCompensation.class)) {
        continue;
      }

      String forStep = method.getAnnotation(SagaCompensation.class).forStep();

      // Check if a method with that name exists in the class
      boolean methodExists = false;
      for (Method m : methods) {
        if (m.getName().equals(forStep)) {
          methodExists = true;
          break;
        }
      }

      if (!methodExists) {
        errors.add(
            "@SagaCompensation on "
                + method.getName()
                + ": forStep '"
                + forStep
                + "' does not reference an existing method in "
                + className);
      } else if (!stepMethods.containsKey(forStep)) {
        errors.add(
            "@SagaCompensation on "
                + method.getName()
                + ": forStep '"
                + forStep
                + "' must reference a @SagaStep method");
      }
    }
  }
}
