package com.flower.persistence;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * What {@link PersistenceProfile} needs from its engine: the store, and which checkpoints to save. One per
 * {@link PersistentFlower}, shared by all its Flows (Event Functions are static, so each Flow's profile state
 * refers to it). Immutable, so thread-safe; the store must be thread-safe too.
 */
public final class PersistenceRuntime {
  private final FlowStore store;
  private final Set<Checkpoint> checkpoints;

  /**
   * @param store where Flows are saved
   * @param checkpoints which checkpoints to save
   */
  public PersistenceRuntime(FlowStore store, Set<Checkpoint> checkpoints) {
    this.store = Objects.requireNonNull(store);
    this.checkpoints =
        Collections.unmodifiableSet(
            checkpoints.isEmpty() ? EnumSet.noneOf(Checkpoint.class) : EnumSet.copyOf(checkpoints));
  }

  public FlowStore store() {
    return store;
  }

  /** Checkpoints that are saved, unmodifiable. */
  public Set<Checkpoint> checkpoints() {
    return checkpoints;
  }

  public boolean saves(Checkpoint checkpoint) {
    return checkpoints.contains(checkpoint);
  }
}
