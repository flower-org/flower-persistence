package com.flower.persistence;

import com.flower.conf.FlowerEngine;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Persistence installed on a {@link FlowerEngine} (e.g. {@code com.flower.engine.Flower}). It isn't an engine:
 * Flows are registered, initialized and run on the engine itself, as usual. Persistence is built from core Flower
 * features, registered on the engine by {@link #install}:
 *
 * <ul>
 *   <li>{@link PersistenceDependencies}, a Dependency Injection profile: the {@link FlowStore}, and which {@link
 *       Checkpoint}s to save;
 *   <li>{@link PersistenceProfile}, a default EventProfile, injected with them: saves {@link
 *       com.flower.persistence.anno.Persistent} Flows at those checkpoints;
 *   <li>a {@link com.flower.conf.FlowerConfigurationValidator}: validates the persistence annotations of every
 *       registered Flow and attached EventProfile inside the engine's {@code initialize()}, before it can run Flows.
 * </ul>
 *
 * <pre>{@code
 * Flower flower = new Flower();
 * FlowerPersistence persistence = FlowerPersistence.install(flower, store);
 * flower.registerFlow(OrderFlow.class);
 * flower.initialize();
 * }</pre>
 *
 * <p>Planned (see docs/persistence.md): persistence-specific operations on this handle, such as resuming saved
 * Flows.
 */
public final class FlowerPersistence {
  /**
   * Checkpoints saved by default: the Flow's start, every Step iteration's outcome, and its end. See
   * docs/persistence.md, "Which checkpoints are saved".
   */
  public static final Set<Checkpoint> DEFAULT_CHECKPOINTS =
      Collections.unmodifiableSet(
          EnumSet.of(
              Checkpoint.BEFORE_FLOW,
              Checkpoint.AFTER_STEP_ITERATION,
              Checkpoint.AFTER_FLOW,
              Checkpoint.FLOW_EXCEPTION));

  private final FlowerEngine engine;
  private final PersistenceDependencies dependencies;

  private FlowerPersistence(FlowerEngine engine, PersistenceDependencies dependencies) {
    this.engine = engine;
    this.dependencies = dependencies;
  }

  /**
   * {@link #install(FlowerEngine, FlowStore, Set)}, saving at {@link #DEFAULT_CHECKPOINTS}.
   *
   * @param engine the engine to add persistence to; {@code initialize()} not called yet
   * @param store where Flows are saved
   * @return the installed persistence
   */
  public static FlowerPersistence install(FlowerEngine engine, FlowStore store) {
    return install(engine, store, DEFAULT_CHECKPOINTS);
  }

  /**
   * Adds persistence to {@code engine}, by registering its DI profile and default EventProfile on it. Install it
   * before the engine is shared with whatever initializes it: the registrations are separate calls, so a concurrent
   * {@code initialize()} could fall between them (then discard the engine).
   *
   * @param engine the engine to add persistence to; {@code initialize()} not called yet
   * @param store where Flows are saved
   * @param checkpoints which checkpoints to save, any of them
   * @return the installed persistence
   * @throws IllegalStateException if {@code initialize()} has been called on {@code engine} (its configuration is
   *     frozen, and its Flows would run without being saved), or persistence is already installed on it
   */
  public static FlowerPersistence install(FlowerEngine engine, FlowStore store, Set<Checkpoint> checkpoints) {
    Objects.requireNonNull(engine, "engine");
    PersistenceDependencies dependencies = new PersistenceDependencies(store, checkpoints);
    // DI profile first: PersistenceProfile's injected fields are resolved when it's registered
    engine.registerDependencyInjectionProfile(PersistenceDependencies.class, dependencies);
    engine.registerEventProfile(PersistenceProfile.class, true);
    engine.registerConfigurationValidator(new PersistenceValidator());
    return new FlowerPersistence(engine, dependencies);
  }

  /** The engine persistence is installed on. */
  public FlowerEngine engine() {
    return engine;
  }

  /** The store and checkpoints Flows are saved with. */
  public PersistenceDependencies dependencies() {
    return dependencies;
  }
}
