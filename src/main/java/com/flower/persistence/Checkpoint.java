package com.flower.persistence;

import com.flower.anno.event.EventType;

/**
 * Points of Flow execution where a Flow is saved. All but the final ones ({@link #isFinal()}) can be resumed
 * from.
 *
 * <p>Each point follows an Event, see {@link #eventType()}, and a Flow is saved once that Event is fully
 * done: all its blocking Event Functions, of all EventProfiles, have completed. Resuming continues with what
 * follows that Event, so the Event itself never fires again.
 *
 * <p>No point lies between a Step Function and its Transit Function: the Step's return value isn't part of
 * the Flow state, and can't be saved in general. A Flow that stops there resumes from its previous save, and
 * runs the Step again.
 *
 * <p>See flower-persistence/docs/persistence.md, "Checkpoints".
 */
public enum Checkpoint {
  /**
   * After {@code BEFORE_FLOW}: the Flow has started.
   *
   * <p>Resume continues with: {@code BEFORE_STEP} of the first Step, and so on.
   */
  CREATED(EventType.BEFORE_FLOW),

  /**
   * After {@code BEFORE_STEP_ITERATION}: a Step iteration is about to run. Reached for every iteration, so a
   * Step that runs repeatedly is saved before each iteration.
   *
   * <p>Resume continues with: {@code BEFORE_EXEC}, then the Step Function (or Simple Step Function).
   */
  BEFORE_STEP(EventType.BEFORE_STEP_ITERATION),

  /**
   * After {@code AFTER_STEP_ITERATION}: a Step iteration is done, and its Transition is decided: to the same
   * Step, a different Step, or terminal. Reached for every iteration.
   *
   * <p>Resume continues with: {@code AFTER_STEP} if the Flow leaves the Step (a different Step, or
   * terminal), then the remaining Transition delay, then either {@code BEFORE_STEP} of a different Step,
   * {@code BEFORE_STEP_ITERATION} of the same Step, or {@code AFTER_FLOW} for a terminal Transition.
   */
  AFTER_STEP(EventType.AFTER_STEP_ITERATION),

  /** After {@code AFTER_FLOW}: the Flow has finished. Final, nothing to resume. */
  FINISHED(EventType.AFTER_FLOW),

  /** After {@code FLOW_EXCEPTION}: the Flow has failed. Final, nothing to resume. */
  FAILED(EventType.FLOW_EXCEPTION);

  final EventType eventType;

  Checkpoint(EventType eventType) {
    this.eventType = eventType;
  }

  /** The Event this point follows. */
  public EventType eventType() {
    return eventType;
  }

  /** True if the Flow is finished or failed, so there's nothing to resume. */
  public boolean isFinal() {
    return eventType() == EventType.AFTER_FLOW || eventType() == EventType.FLOW_EXCEPTION;
  }
}
