package com.flower.persistence;

import com.flower.conf.FlowerConfiguration;
import com.flower.conf.FlowerConfigurationValidator;
import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.Persistent;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Startup validation of the persistence annotations, registered by {@link FlowerPersistence#install}; runs inside
 * the engine's {@code initialize()}, before it can run Flows. Checks every registered Flow and every EventProfile
 * attached to one. See docs/persistence.md, "Restrictions on persistent Flows".
 *
 * <ul>
 *   <li>the annotation rules of {@link PersistentStateMapping}, on {@code @Persistent} types;
 *   <li>{@code @Persistent} Flows: no {@code @State} name shadowing a parent's (the codec lets the child's win, as
 *       Flower does, but records are keyed by name, so the parent's would silently not be saved);
 *   <li>stray {@code @Persist}: on a type that isn't {@code @Persistent}, or its Java superclasses;
 *   <li>non-abstract {@code @Persistent} Flows: a no-arg constructor (restore creates them), and {@link
 *       PersistenceProfile} attached (otherwise they'd silently never be saved).
 * </ul>
 *
 * <p>The checks are independent, so one failing doesn't hide the others, and all errors, of all types, are reported
 * together, sorted, in one {@link IllegalStateException}; the exceptions behind them are attached as suppressed.
 * Only {@link PersistentStateMapping}'s own rules stop at a type's first violation.
 */
final class PersistenceValidator implements FlowerConfigurationValidator {
  /** One validation problem, and the exception behind it, if any. */
  private static final class Problem {
    final String message;
    @Nullable final Throwable cause;

    Problem(String message, @Nullable Throwable cause) {
      this.message = message;
      this.cause = cause;
    }
  }

  @Override
  public void validate(FlowerConfiguration configuration) {
    List<Problem> problems = new ArrayList<>();
    Set<Class<?>> eventProfiles = new LinkedHashSet<>();
    for (Class<?> flowType : configuration.getFlowTypes()) {
      Set<Class<?>> attached = configuration.getEventProfiles(flowType);
      eventProfiles.addAll(attached);
      if (!checkType(flowType, problems)) {
        continue;
      }
      checkNoShadowedState(flowType, problems);
      if (Modifier.isAbstract(flowType.getModifiers())) {
        continue;
      }
      if (!hasNoArgConstructor(flowType)) {
        problems.add(
            new Problem(
                String.format(
                    "@Persistent Flow [%s] needs a no-arg constructor (it may be private): restoring creates it",
                    flowType.getName()),
                null));
      }
      if (!attached.contains(PersistenceProfile.class)) {
        problems.add(
            new Problem(
                String.format(
                    "@Persistent Flow [%s] doesn't have %s attached (e.g. disabled with "
                        + "@DisableDefaultEventProfiles), so it would never be saved",
                    flowType.getName(), PersistenceProfile.class.getSimpleName()),
                null));
      }
    }
    for (Class<?> eventProfile : eventProfiles) {
      checkType(eventProfile, problems);
    }
    if (!problems.isEmpty()) {
      // Flow types come in no particular order: sort, for reproducible reports
      problems.sort(Comparator.comparing(problem -> problem.message));
      List<String> messages = new ArrayList<>();
      for (Problem problem : problems) {
        messages.add(problem.message);
      }
      IllegalStateException failure =
          new IllegalStateException("Invalid persistence annotations:\n - " + String.join("\n - ", messages));
      for (Problem problem : problems) {
        if (problem.cause != null) {
          failure.addSuppressed(problem.cause);
        }
      }
      throw failure;
    }
  }

  /**
   * Checks {@code type}'s annotations: its {@link PersistentStateMapping} if it's {@code @Persistent} (directly or
   * inherited), otherwise that it has no stray {@code @Persist}.
   *
   * @return whether {@code type} is {@code @Persistent}, even if its mapping is invalid
   */
  private static boolean checkType(Class<?> type, List<Problem> problems) {
    if (type.getAnnotation(Persistent.class) != null) {
      try {
        PersistentStateMapping.of(type);
      } catch (RuntimeException e) {
        problems.add(new Problem(e.getMessage() != null ? e.getMessage() : e.toString(), e));
      }
      return true;
    }
    // Any @Persist is a forgotten @Persistent
    for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
      for (Field field : c.getDeclaredFields()) {
        if (field.isAnnotationPresent(Persist.class)) {
          problems.add(
              new Problem(
                  String.format(
                      "@Persist field [%s] of [%s] is never saved: [%s] isn't @Persistent",
                      field.getName(), c.getName(), type.getName()),
                  null));
        }
      }
    }
    return false;
  }

  private static void checkNoShadowedState(Class<?> flowType, List<Problem> problems) {
    Map<String, Class<?>> declaredBy = new HashMap<>();
    // Closest first: a name already seen is declared again by a parent
    for (Class<?> c : PersistentStateMapping.flowChain(flowType)) {
      for (String name : PersistentStateMapping.declaredStateFields(c).keySet()) {
        Class<?> child = declaredBy.putIfAbsent(name, c);
        if (child != null) {
          problems.add(
              new Problem(
                  String.format(
                      "@State [%s] of @Persistent Flow [%s] is declared both by [%s] and its parent [%s]: saved "
                          + "records are keyed by @State name",
                      name, flowType.getName(), child.getName(), c.getName()),
                  null));
        }
      }
    }
  }

  private static boolean hasNoArgConstructor(Class<?> type) {
    for (Constructor<?> constructor : type.getDeclaredConstructors()) {
      if (constructor.getParameterCount() == 0) {
        return true;
      }
    }
    return false;
  }
}
