package com.flower.persistence;

import com.flower.anno.event.EventType;
import java.util.EnumMap;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * Points of Flow execution where a Flow can be saved: right after an Event, see {@link #eventType()}. Mirrors
 * {@link EventType}, with the same names, except {@code BEFORE_EXEC}, {@code AFTER_EXEC} and
 * {@code BEFORE_TRANSIT}.
 *
 * <p>A Flow is saved once the Event is fully done: all its blocking Event Functions, of all EventProfiles,
 * have completed. Resuming continues with what follows that Event, so the Event itself never fires again. All
 * but the final checkpoints ({@link #isFinal()}) can be resumed from.
 *
 * <p>Not checkpoints:
 *
 * <ul>
 *   <li>{@code AFTER_EXEC} and {@code BEFORE_TRANSIT} lie between a Step Function and its Transit Function:
 *       resuming there needs the Step's return value, or the exception the Transit Function catches. They
 *       aren't part of the Flow state, and how to serialize them is undefined. A Flow that stops there resumes
 *       from its previous save, and runs the Step again.
 *   <li>{@code BEFORE_EXEC} runs inside the Step's catching scope: an exception there, like one of the Step
 *       Function, is passed to a Transit Function that catches exceptions ({@code @InRetOrException}). So a
 *       failed save there would reach business error handling as if the Step had failed. {@code
 *       BEFORE_STEP_ITERATION}, right before it, is saved instead.
 * </ul>
 *
 * <p>Besides the Flow's state, a checkpoint holds what resuming from it needs: nothing, the Step
 * ({@link #hasStep()}), the Step and its decided Transition ({@link #hasTransition()}), or the Flow's error
 * ({@code FLOW_EXCEPTION}).
 *
 * <p>See flower-persistence/docs/persistence.md, "Checkpoints".
 */
public enum Checkpoint {
  /** The Flow has started. Resume continues with {@code BEFORE_STEP} of the first Step. */
  BEFORE_FLOW(EventType.BEFORE_FLOW),
  /** The Flow has finished. Final, nothing to resume. */
  AFTER_FLOW(EventType.AFTER_FLOW),
  /** The Flow has entered a Step. Resume continues with {@code BEFORE_STEP_ITERATION}. */
  BEFORE_STEP(EventType.BEFORE_STEP),
  /**
   * The Flow has left a Step: to a different Step, or terminal. Resume continues with the remaining Transition
   * delay, then {@code BEFORE_STEP} of the next Step, or {@code AFTER_FLOW}.
   */
  AFTER_STEP(EventType.AFTER_STEP),
  /**
   * A Step iteration is about to run. Resume continues with {@code BEFORE_EXEC}, then the Step Function (or
   * Simple Step Function).
   */
  BEFORE_STEP_ITERATION(EventType.BEFORE_STEP_ITERATION),
  /**
   * A Step iteration is done. Resume continues with {@code AFTER_STEP} if the Transition leaves the Step, the
   * remaining Transition delay, then the next Step (or its next iteration), or {@code AFTER_FLOW}.
   */
  AFTER_STEP_ITERATION(EventType.AFTER_STEP_ITERATION),
  /** The Transition is decided. Resume continues with {@code AFTER_STEP_ITERATION}. */
  AFTER_TRANSIT(EventType.AFTER_TRANSIT),
  /** The Flow has failed. Final, nothing to resume. */
  FLOW_EXCEPTION(EventType.FLOW_EXCEPTION);

  private static final Map<EventType, Checkpoint> BY_EVENT_TYPE = new EnumMap<>(EventType.class);

  static {
    for (Checkpoint checkpoint : values()) {
      BY_EVENT_TYPE.put(checkpoint.eventType, checkpoint);
    }
  }

  final EventType eventType;

  Checkpoint(EventType eventType) {
    this.eventType = eventType;
  }

  /** The Event this checkpoint follows. */
  public EventType eventType() {
    return eventType;
  }

  /**
   * The checkpoint that follows {@code eventType}.
   *
   * @param eventType an Event
   * @return the checkpoint whose {@link #eventType()} it is, or null for {@code BEFORE_EXEC}, {@code AFTER_EXEC}
   *     and {@code BEFORE_TRANSIT}
   */
  @Nullable
  public static Checkpoint of(EventType eventType) {
    return BY_EVENT_TYPE.get(eventType);
  }

  /** True if the Flow is finished or failed, so there's nothing to resume. */
  public boolean isFinal() {
    return this == AFTER_FLOW || this == FLOW_EXCEPTION;
  }

  /** True if the checkpoint holds the current Step: all Step-level checkpoints. */
  public boolean hasStep() {
    switch (this) {
      case BEFORE_STEP:
      case AFTER_STEP:
      case BEFORE_STEP_ITERATION:
      case AFTER_STEP_ITERATION:
      case AFTER_TRANSIT:
        return true;
      default:
        return false;
    }
  }

  /**
   * True if the checkpoint holds the Step's decided Transition: next Step (or terminal) and delay. These are
   * the checkpoints after the Transit Function.
   */
  public boolean hasTransition() {
    switch (this) {
      case AFTER_TRANSIT:
      case AFTER_STEP_ITERATION:
      case AFTER_STEP:
        return true;
      default:
        return false;
    }
  }
}
