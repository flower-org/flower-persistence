package com.flower.persistence;

import com.flower.conf.FlowId;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * A Flow couldn't be saved because its state couldn't be serialized: a value in a saved field its serializer
 * can't handle, or invalid persistence annotations. The store wasn't even called.
 *
 * <p>Unlike {@link FlowPersistenceException} (persistence unavailable: the Flow is fine and continues from its
 * last checkpoint), this is a bug in the application, and retrying can't help: the same code would reach the
 * same state and fail again, re-running every Step since the last checkpoint each time. So it fails the Flow
 * like any other error: {@code FLOW_EXCEPTION} Event Functions handle it as a Flow failure, and the Flow is
 * marked failed in the store ({@link FlowStore#fail}, without any serializer, since its state can't be
 * serialized). It isn't resumed.
 *
 * <p>See docs/persistence.md, "Failed saves".
 */
public class FlowSerializationException extends RuntimeException {
  private final FlowId flowId;
  private final Checkpoint at;

  /**
   * @param flowId the Flow that couldn't be saved
   * @param at the checkpoint whose save failed
   * @param message what happened
   * @param cause the serializer's or annotations' exception
   */
  public FlowSerializationException(FlowId flowId, Checkpoint at, String message, @Nullable Throwable cause) {
    super(String.format("Flow [%s] not saved at %s: %s", flowId, at, message), cause);
    this.flowId = Objects.requireNonNull(flowId);
    this.at = Objects.requireNonNull(at);
  }

  /** The Flow that couldn't be saved. */
  public FlowId flowId() {
    return flowId;
  }

  /** The checkpoint whose save failed. */
  public Checkpoint at() {
    return at;
  }
}
