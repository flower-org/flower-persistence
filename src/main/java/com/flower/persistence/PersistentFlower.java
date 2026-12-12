package com.flower.persistence;

import com.flower.conf.EventExceptionHandler;
import com.flower.conf.FlowExec;
import com.flower.conf.FlowResumer;
import com.flower.conf.FlowerEngine;
import com.flower.conf.PresetInjectedFields;
import com.flower.conf.UnattachedEventProfileStates;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A {@link FlowerEngine} with persistence: wraps any engine (e.g. {@code com.flower.engine.Flower}) and adds
 * persistence on top, delegating everything else.
 *
 * <p>Saves {@link com.flower.persistence.anno.Persistent} Flows to a {@link FlowStore} at the configured
 * {@link Checkpoint}s: on creation, it registers {@link PersistenceProfile} as a default EventProfile of the
 * wrapped engine, so wrap the engine before initializing it.
 *
 * <p>Planned (see docs/persistence.md):
 *
 * <ul>
 *   <li>{@link #initialize}: after the engine's, validate every registered Flow ({@link #getFlowTypes}) and
 *       its effective EventProfiles ({@link #getEventProfiles}) once: the persistence annotations, stray
 *       {@code @Persist}, and {@code @Persistent} Flows the persistence EventProfile isn't attached to (fail,
 *       or only warn with a {@code MissingPersistenceProfile.WARN} option);
 *   <li>resuming saved Flows.
 * </ul>
 */
public class PersistentFlower implements FlowerEngine {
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
  private final PersistenceRuntime runtime;

  /**
   * Saves at {@link #DEFAULT_CHECKPOINTS}.
   *
   * @param engine the engine to add persistence to; not initialized yet
   * @param store where Flows are saved
   */
  public PersistentFlower(FlowerEngine engine, FlowStore store) {
    this(engine, store, DEFAULT_CHECKPOINTS);
  }

  /**
   * @param engine the engine to add persistence to; not initialized yet
   * @param store where Flows are saved
   * @param checkpoints which checkpoints to save, any of them
   * @throws IllegalStateException if {@code engine} is already initialized: {@link PersistenceProfile} couldn't
   *     be attached to its Flows anymore, and they'd run without being saved
   */
  public PersistentFlower(FlowerEngine engine, FlowStore store, Set<Checkpoint> checkpoints) {
    this.engine = Objects.requireNonNull(engine);
    if (isInitialized(engine)) {
      throw new IllegalStateException(
          "Wrap the engine in PersistentFlower before initializing it: Flows of an initialized engine can't get "
              + "the persistence EventProfile anymore, and would run without being saved");
    }
    this.runtime = new PersistenceRuntime(store, checkpoints);
    PersistenceRuntime profileRuntime = runtime;
    engine.registerEventProfile(PersistenceProfile.class, true, () -> new PersistenceProfile(profileRuntime));
  }

  /** {@link FlowerEngine#getFlowTypes()} fails with IllegalStateException until the engine is initialized. */
  static boolean isInitialized(FlowerEngine engine) {
    try {
      engine.getFlowTypes();
      return true;
    } catch (IllegalStateException e) {
      return false;
    }
  }

  /** The store and checkpoints Flows are saved with. */
  public PersistenceRuntime runtime() {
    return runtime;
  }

  /** The wrapped engine. */
  public FlowerEngine engine() {
    return engine;
  }

  @Override
  public void setEventExceptionHandler(EventExceptionHandler handler) {
    engine.setEventExceptionHandler(handler);
  }

  @Override
  public void setUnattachedEventProfileStates(UnattachedEventProfileStates policy) {
    engine.setUnattachedEventProfileStates(policy);
  }

  @Override
  public UnattachedEventProfileStates getUnattachedEventProfileStates() {
    return engine.getUnattachedEventProfileStates();
  }

  @Override
  public void setPresetInjectedFields(PresetInjectedFields policy) {
    engine.setPresetInjectedFields(policy);
  }

  @Override
  public PresetInjectedFields getPresetInjectedFields() {
    return engine.getPresetInjectedFields();
  }

  @Override
  public <P> void registerDependencyInjectionProfile(Class<P> type, P instance, boolean isDefault) {
    engine.registerDependencyInjectionProfile(type, instance, isDefault);
  }

  @Override
  public void registerDependencyInjectionProfile(Object instance, boolean isDefault) {
    engine.registerDependencyInjectionProfile(instance, isDefault);
  }

  @Override
  public void registerFlow(Class<?>... flowTypes) {
    engine.registerFlow(flowTypes);
  }

  @Override
  public void registerFlowWithDependencies(Class<?>... flowTypes) {
    engine.registerFlowWithDependencies(flowTypes);
  }

  @Override
  public void registerGlobalFunctions(Class<?> globalFunctionContainer) {
    engine.registerGlobalFunctions(globalFunctionContainer);
  }

  @Override
  public void registerEventProfile(Class<?> eventProfileContainer) {
    engine.registerEventProfile(eventProfileContainer);
  }

  @Override
  public void registerEventProfile(Class<?> eventProfileContainer, boolean isDefault) {
    engine.registerEventProfile(eventProfileContainer, isDefault);
  }

  @Override
  public <P> void registerEventProfile(
      Class<P> eventProfileContainer, boolean isDefault, Supplier<P> stateFactory) {
    engine.registerEventProfile(eventProfileContainer, isDefault, stateFactory);
  }

  @Override
  public <P> P newEventProfileState(Class<P> eventProfileContainer) {
    return engine.newEventProfileState(eventProfileContainer);
  }

  @Override
  public void initialize() {
    engine.initialize();
  }

  @Override
  public <T> FlowExec<T> getFlowExec(Class<T> flowType) {
    return engine.getFlowExec(flowType);
  }

  @Override
  public <T> FlowResumer<T> getFlowResumer(Class<T> flowType) {
    return engine.getFlowResumer(flowType);
  }

  @Override
  public Set<Class<?>> getFlowTypes() {
    return engine.getFlowTypes();
  }

  @Override
  public Set<Class<?>> getEventProfiles(Class<?> flowType) {
    return engine.getEventProfiles(flowType);
  }

  @Override
  public void shutdownScheduler() {
    engine.shutdownScheduler();
  }
}
