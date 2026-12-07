package com.flower.persistence;

import com.flower.conf.EventExceptionHandler;
import com.flower.conf.FlowExec;
import com.flower.conf.FlowResumer;
import com.flower.conf.FlowerEngine;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A {@link FlowerEngine} with persistence: wraps any engine (e.g. {@code com.flower.engine.Flower}) and adds
 * persistence on top, delegating everything else.
 *
 * <p>Skeleton for now: it only delegates. Planned (see docs/persistence.md):
 *
 * <ul>
 *   <li>{@link #initialize}: after the engine's, validate every registered Flow ({@link #getFlowTypes}) and
 *       its effective EventProfiles ({@link #getEventProfiles}) once: the persistence annotations, stray
 *       {@code @Persist}, and {@code @Persistent} Flows the persistence EventProfile isn't attached to (fail,
 *       or only warn with a {@code MissingPersistenceProfile.WARN} option);
 *   <li>saving Flows at their checkpoints, and resuming them.
 * </ul>
 */
public class PersistentFlower implements FlowerEngine {
  private final FlowerEngine engine;

  /** @param engine the engine to add persistence to */
  public PersistentFlower(FlowerEngine engine) {
    this.engine = Objects.requireNonNull(engine);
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
