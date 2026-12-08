package io.github.gkosharovdev.sagaforge.core.spi.model;

import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The registry of message types by stable name ({@code specs/024-stable-message-names}): turns the
 * payload type stored with a message back into its class. A message store reads every stored
 * message through one.
 *
 * <p>A name a registered type declares resolves to that type. Any other name is taken as a fully
 * qualified class name and loaded, which is how every type that declares no name, framework types
 * and rows written before a type declared its name are read. Two registered types with the same
 * name are refused (rule R36).
 *
 * <p>Immutable and thread-safe.
 */
public final class MessageTypes {

  private static final MessageTypes NONE = new MessageTypes(Map.of());

  private final Map<String, Class<?>> named;

  private MessageTypes(Map<String, Class<?>> named) {
    this.named = named;
  }

  /**
   * A registry with no declared names: every payload type is loaded as a class name, as before 024.
   *
   * @return the shared empty registry
   */
  public static MessageTypes none() {
    return NONE;
  }

  /**
   * The registry of a model: the command and domain event types among {@code classes}, the
   * parameter types of their {@code @Saga} classes' {@code @SagaStep} methods, and the command
   * types their command handlers take.
   *
   * @param domainTypes the enabled vocabularies; non-null
   * @param classes the model's classes, as registered with the runtime, plus any message type that
   *     no saga or handler names; non-null
   * @return the registry of every reached message type that declares a name
   * @throws IllegalArgumentException if an argument is null, or two reached message types have the
   *     same name (rule R36)
   */
  public static MessageTypes of(DomainTypes domainTypes, Collection<Class<?>> classes) {
    if (domainTypes == null || classes == null) {
      throw new IllegalArgumentException("domainTypes and classes must not be null");
    }
    Set<Class<?>> messages = messageTypesOf(domainTypes, classes);
    List<String> duplicates = duplicates(domainTypes, messages);
    if (!duplicates.isEmpty()) {
      throw new IllegalArgumentException(String.join("; ", duplicates));
    }
    Map<String, Class<?>> named = new LinkedHashMap<>();
    messages.forEach(
        type -> domainTypes.declaredMessageName(type).ifPresent(name -> named.put(name, type)));
    return named.isEmpty() ? NONE : new MessageTypes(Map.copyOf(named));
  }

  /**
   * The command and domain event types among {@code classes} and reached from their saga steps and
   * command handlers, in discovery order.
   *
   * @param domainTypes the enabled vocabularies
   * @param classes the model's classes
   * @return the message types
   */
  static Set<Class<?>> messageTypesOf(DomainTypes domainTypes, Collection<Class<?>> classes) {
    Set<Class<?>> messages = new LinkedHashSet<>();
    for (Class<?> type : classes) {
      addIfMessage(domainTypes, messages, type);
      if (type.isAnnotationPresent(Saga.class)) {
        for (Method method : sorted(type.getDeclaredMethods())) {
          if (method.isAnnotationPresent(SagaStep.class)) {
            addIfMessage(domainTypes, messages, method.getParameterTypes());
          }
        }
        continue;
      }
      List<Executable> members = new ArrayList<>(sorted(type.getDeclaredMethods()));
      for (Constructor<?> constructor : type.getDeclaredConstructors()) {
        members.add(constructor);
      }
      for (Executable member : members) {
        if (domainTypes.commandHandler(member).isPresent()) {
          addIfMessage(domainTypes, messages, member.getParameterTypes());
        }
      }
    }
    return messages;
  }

  /**
   * Rule R36: no two of {@code messageTypes} answer to the same name. A type answers to its
   * {@linkplain DomainTypes#messageName stable name} (its class name if it declares none) and, when
   * it declares one, also to its class name, under which rows written before it declared its name
   * are read.
   *
   * @param domainTypes the enabled vocabularies; non-null
   * @param messageTypes command and domain event types; non-null
   * @return one text per shared name, in name order; empty if every name is unique
   */
  public static List<String> duplicates(
      DomainTypes domainTypes, Collection<Class<?>> messageTypes) {
    Map<String, Set<Class<?>>> byName = new TreeMap<>();
    for (Class<?> type : messageTypes) {
      byName
          .computeIfAbsent(domainTypes.messageName(type), name -> new LinkedHashSet<>())
          .add(type);
      if (domainTypes.declaredMessageName(type).isPresent()) {
        // Rows written before the type declared its name still carry its class name.
        byName.computeIfAbsent(type.getName(), name -> new LinkedHashSet<>()).add(type);
      }
    }
    List<String> texts = new ArrayList<>();
    byName.forEach(
        (name, types) -> {
          if (types.size() > 1) {
            texts.add(
                "Message types "
                    + types.stream()
                        .map(Class::getName)
                        .sorted()
                        .reduce((a, b) -> a + " and " + b)
                        .orElseThrow()
                    + " share the name '"
                    + name
                    + "' (R36); give each command and event a unique name");
          }
        });
    return List.copyOf(texts);
  }

  /**
   * The class a stored payload type names: the registered type declaring that name, else the class
   * of that fully qualified name.
   *
   * @param name a stored payload type; non-blank
   * @param classLoader loads a class name that is not a registered name; non-null
   * @return the payload's class
   * @throws ClassNotFoundException if the name is neither registered nor a loadable class name
   */
  public Class<?> resolve(String name, ClassLoader classLoader) throws ClassNotFoundException {
    Class<?> type = named.get(name);
    if (type != null) {
      return type;
    }
    try {
      return Class.forName(name, false, classLoader);
    } catch (ClassNotFoundException notAClass) {
      throw new ClassNotFoundException(
          "no message type is registered under the name '"
              + name
              + "' and no class has that name; register the type that declares it with the"
              + " message store's MessageTypes",
          notAClass);
    }
  }

  /**
   * @return the registered types by declared name; unmodifiable
   */
  public Map<String, Class<?>> named() {
    return named;
  }

  @Override
  public String toString() {
    return "MessageTypes" + named.keySet();
  }

  private static void addIfMessage(
      DomainTypes domainTypes, Set<Class<?>> messages, Class<?>... candidates) {
    for (Class<?> candidate : candidates) {
      if (domainTypes.isCommand(candidate) || domainTypes.isDomainEvent(candidate)) {
        messages.add(candidate);
      }
    }
  }

  private static List<Method> sorted(Method[] methods) {
    List<Method> list = new ArrayList<>(List.of(methods));
    list.sort(Comparator.comparing(Method::getName));
    return list;
  }
}
