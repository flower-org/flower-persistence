package com.flower.persistence;

import com.flower.conf.FlowId;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * A Flow couldn't be saved because persistence is unavailable: the store failed, rejected the write (e.g. another
 * executor owns the Flow), or the Flow was already marked as not savable on this executor after an earlier
 * failed write.
 *
 * <p>Not for state that can't be serialized: that's a bug, which retrying can't fix, and fails the Flow with
 * {@link FlowSerializationException} instead.
 *
 * <p>It fails the Flow through the normal path, so {@code FLOW_EXCEPTION} fires as usual. But the Flow itself
 * hasn't failed: the store keeps its last good record, and the Flow is resumed from it, here after a restart
 * or on another executor. So {@code FLOW_EXCEPTION} Event Functions should check {@link #isCause(Throwable)}:
 *
 * <ul>
 *   <li>local cleanup (connections, subscriptions, caches) runs as usual;
 *   <li>business compensation (e.g. cancelling orders) and outcome reporting ("Flow failed" alerts, failure
 *       metrics) are skipped: the Flow continues elsewhere;
 *   <li>the persistence layer doesn't save the Flow at {@link Checkpoint#FLOW_EXCEPTION}.
 * </ul>
 *
 * <p>See flower-persistence/docs/persistence.md, "Failed saves".
 */
public class FlowPersistenceException extends RuntimeException {
  private final FlowId flowId;
  private final Checkpoint at;

  /**
   * @param flowId the Flow that couldn't be saved
   * @param at the point whose save failed
   * @param message what happened
   * @param cause the store's exception, if any
   */
  public FlowPersistenceException(
      FlowId flowId, Checkpoint at, String message, @Nullable Throwable cause) {
    super(
        String.format("Flow [%s] not saved at %s: %s", flowId, at, message),
        cause);
    this.flowId = Objects.requireNonNull(flowId);
    this.at = Objects.requireNonNull(at);
  }

  /** The Flow that couldn't be saved. */
  public FlowId flowId() {
    return flowId;
  }

  /** The point whose save failed. */
  public Checkpoint at() {
    return at;
  }

  /**
   * Whether {@code t} is, or was caused by, a {@link FlowPersistenceException}: checks {@code t}, its causes,
   * and their suppressed exceptions.
   *
   * @param t e.g. the {@code @FlowException} of a {@code FLOW_EXCEPTION} Event Function
   * @return true if the Flow failed because it couldn't be saved, not on its own
   */
  public static boolean isCause(@Nullable Throwable t) {
    return find(t) != null;
  }

  /**
   * The {@link FlowPersistenceException} in {@code t}, its causes, or their suppressed exceptions.
   *
   * @param t e.g. the {@code @FlowException} of a {@code FLOW_EXCEPTION} Event Function
   * @return the first one found, or null
   */
  @Nullable
  public static FlowPersistenceException find(@Nullable Throwable t) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Deque<Throwable> toCheck = new ArrayDeque<>();
    if (t != null) {
      toCheck.add(t);
    }
    while (!toCheck.isEmpty()) {
      Throwable current = toCheck.poll();
      if (!seen.add(current)) {
        continue;
      }
      if (current instanceof FlowPersistenceException) {
        return (FlowPersistenceException) current;
      }
      Throwable cause = current.getCause();
      if (cause != null) {
        toCheck.add(cause);
      }
      Collections.addAll(toCheck, current.getSuppressed());
    }
    return null;
  }
}
