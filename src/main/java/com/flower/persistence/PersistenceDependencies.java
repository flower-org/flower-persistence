package com.flower.persistence;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Dependency Injection profile of {@link PersistenceProfile}: the store, and which checkpoints to save. One per
 * engine, registered by {@link FlowerPersistence#install} (not as a default), and injected into each Flow's
 * profile state with {@code @Inject}. Flows may {@code @Inject} it too, e.g. to read the {@link FlowStore}.
 * Immutable, so thread-safe; the store must be thread-safe too.
 */
@DependencyInjectionProfile
public final class PersistenceDependencies {
  private final FlowStore flowStore;
  private final Set<Checkpoint> checkpoints;

  /**
   * @param flowStore where Flows are saved
   * @param checkpoints which checkpoints to save
   */
  public PersistenceDependencies(FlowStore flowStore, Set<Checkpoint> checkpoints) {
    this.flowStore = Objects.requireNonNull(flowStore);
    this.checkpoints =
        Collections.unmodifiableSet(
            checkpoints.isEmpty() ? EnumSet.noneOf(Checkpoint.class) : EnumSet.copyOf(checkpoints));
  }

  /** Injected as {@code flowStore}. */
  @DependencyInjectionState
  public FlowStore getFlowStore() {
    return flowStore;
  }

  /** Checkpoints that are saved, unmodifiable. Injected as {@code checkpoints}. */
  @DependencyInjectionState
  public Set<Checkpoint> getCheckpoints() {
    return checkpoints;
  }
}
