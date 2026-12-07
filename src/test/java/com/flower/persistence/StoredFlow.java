package com.flower.persistence;

import java.util.Objects;
import javax.annotation.Nullable;

/** A Flow's latest record in {@link InMemoryFlowStore}: a checkpoint, or a failure without one. */
public final class StoredFlow {
  private final String flowId;
  private final String flowTypeName;
  private final long version;
  @Nullable private final byte[] checkpoint;
  @Nullable private final String failure;

  /**
   * @param flowId serialized {@code FlowId}
   * @param flowTypeName {@code @FlowType} name
   * @param version save count, at least 1
   * @param checkpoint serialized {@link FlowCheckpoint}, or null if marked failed; not copied
   * @param failure the failure, if marked failed with {@link FlowStore#fail}
   */
  public StoredFlow(
      String flowId, String flowTypeName, long version, @Nullable byte[] checkpoint, @Nullable String failure) {
    if (version < 1) {
      throw new IllegalArgumentException("Version must be at least 1: " + version);
    }
    if ((checkpoint == null) == (failure == null)) {
      throw new IllegalArgumentException("Exactly one of checkpoint and failure");
    }
    this.flowId = Objects.requireNonNull(flowId);
    this.flowTypeName = Objects.requireNonNull(flowTypeName);
    this.version = version;
    this.checkpoint = checkpoint;
    this.failure = failure;
  }

  public String flowId() {
    return flowId;
  }

  public String flowTypeName() {
    return flowTypeName;
  }

  public long version() {
    return version;
  }

  /** Serialized {@link FlowCheckpoint}, or null if marked failed; don't modify. */
  @Nullable
  public byte[] checkpoint() {
    return checkpoint;
  }

  /** The failure if marked failed with {@link FlowStore#fail}, else null. */
  @Nullable
  public String failure() {
    return failure;
  }

  @Override
  public String toString() {
    return "StoredFlow{" + flowId + ", " + flowTypeName + ", v" + version
        + (failure != null ? ", failed: " + failure : ", " + Objects.requireNonNull(checkpoint).length + " bytes")
        + "}";
  }
}
