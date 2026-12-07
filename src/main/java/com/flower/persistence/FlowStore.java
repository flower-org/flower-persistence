package com.flower.persistence;

import java.util.concurrent.CompletableFuture;

/**
 * Where saved Flows are kept: the latest checkpoint of each Flow, with a version that grows by one on every
 * save. Writes are conditional on the version, so a stale writer can't overwrite a newer checkpoint.
 *
 * <p>All methods are async and must not block the caller: they're called from Flower's scheduler threads.
 * Implementations must be thread-safe.
 *
 * <p>No ownership yet (see docs/persistence.md, "Ownership"): any executor may save any Flow.
 */
public interface FlowStore {
  /**
   * Saves a Flow's latest checkpoint, if the stored version is {@code expectedVersion}.
   *
   * @param flowId serialized {@code FlowId}
   * @param flowTypeName {@code @FlowType} name: needed to read the checkpoint back, so it's kept outside its bytes
   * @param expectedVersion version of the Flow's last save; 0 - not saved yet
   * @param checkpoint serialized {@link FlowCheckpoint}
   * @return the new version, {@code expectedVersion + 1}; fails if the stored version differs, or the write
   *     fails
   */
  CompletableFuture<Long> save(String flowId, String flowTypeName, long expectedVersion, byte[] checkpoint);

  /**
   * Marks a Flow as failed, for good, if the stored version is {@code expectedVersion}: used when the Flow
   * failed and its state can't be serialized (e.g. a value its serializer can't handle, or a broken
   * serializer), so no checkpoint can be written. Stored without any serializer, e.g. as a status and the error
   * text, so it's always readable. A failed Flow is final: it isn't resumed, like one saved at
   * {@link Checkpoint#FLOW_EXCEPTION}.
   *
   * @param flowId serialized {@code FlowId}
   * @param flowTypeName {@code @FlowType} name
   * @param expectedVersion version of the Flow's last save; 0 - not saved yet
   * @param error the Flow's failure, as text
   * @return the new version, {@code expectedVersion + 1}; fails if the stored version differs, or the write
   *     fails
   */
  CompletableFuture<Long> fail(String flowId, String flowTypeName, long expectedVersion, String error);
}
