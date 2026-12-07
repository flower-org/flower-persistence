package com.flower.persistence;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;

/** A {@link FlowStore} in memory, for tests. Thread-safe; completes every call immediately. */
public class InMemoryFlowStore implements FlowStore {
  private final Map<String, StoredFlow> flows = new ConcurrentHashMap<>();

  @Override
  public CompletableFuture<Long> save(String flowId, String flowTypeName, long expectedVersion, byte[] checkpoint) {
    return write(flowId, flowTypeName, expectedVersion, Arrays.copyOf(checkpoint, checkpoint.length), null);
  }

  @Override
  public CompletableFuture<Long> fail(String flowId, String flowTypeName, long expectedVersion, String error) {
    return write(flowId, flowTypeName, expectedVersion, null, error);
  }

  CompletableFuture<Long> write(
      String flowId, String flowTypeName, long expectedVersion, @Nullable byte[] checkpoint, @Nullable String failure) {
    try {
      StoredFlow saved =
          flows.compute(
              flowId,
              (id, current) -> {
                long currentVersion = current == null ? 0 : current.version();
                if (currentVersion != expectedVersion) {
                  throw new IllegalStateException(
                      String.format(
                          "Flow [%s] is at version %d, not %d", flowId, currentVersion, expectedVersion));
                }
                return new StoredFlow(flowId, flowTypeName, expectedVersion + 1, checkpoint, failure);
              });
      return CompletableFuture.completedFuture(saved.version());
    } catch (RuntimeException e) {
      return CompletableFuture.failedFuture(e);
    }
  }

  /**
   * @param flowId serialized {@code FlowId}
   * @return the Flow's latest record, or empty if it was never saved
   */
  public Optional<StoredFlow> get(String flowId) {
    return Optional.ofNullable(flows.get(flowId));
  }
}
