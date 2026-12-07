package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.flower.anno.event.EventType;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

public class CheckpointTest {
  /** BEFORE_EXEC: inside the Step's catching scope; AFTER_EXEC, BEFORE_TRANSIT: need the Step's return value. */
  static final Set<EventType> NOT_CHECKPOINTS =
      EnumSet.of(EventType.BEFORE_EXEC, EventType.AFTER_EXEC, EventType.BEFORE_TRANSIT);

  @Test
  void mirrorsEventTypesExceptAroundTheStepFunction() {
    for (EventType eventType : EventType.values()) {
      Checkpoint checkpoint = Checkpoint.of(eventType);
      if (NOT_CHECKPOINTS.contains(eventType)) {
        assertNull(checkpoint, eventType.name());
      } else {
        assertSame(eventType, checkpoint.eventType(), eventType.name());
        assertEquals(eventType.name(), checkpoint.name());
      }
    }
    assertEquals(EventType.values().length - NOT_CHECKPOINTS.size(), Checkpoint.values().length);
  }

  @Test
  void onlyFlowEndsAreFinal() {
    assertEquals(
        EnumSet.of(Checkpoint.AFTER_FLOW, Checkpoint.FLOW_EXCEPTION), matching(Checkpoint::isFinal));
  }

  @Test
  void stepLevelCheckpointsHoldTheStep() {
    assertEquals(
        EnumSet.of(
            Checkpoint.BEFORE_STEP,
            Checkpoint.AFTER_STEP,
            Checkpoint.BEFORE_STEP_ITERATION,
            Checkpoint.AFTER_STEP_ITERATION,
            Checkpoint.AFTER_TRANSIT),
        matching(Checkpoint::hasStep));
  }

  @Test
  void checkpointsAfterTheDecidedTransitionHoldIt() {
    assertEquals(
        EnumSet.of(Checkpoint.AFTER_STEP, Checkpoint.AFTER_STEP_ITERATION, Checkpoint.AFTER_TRANSIT),
        matching(Checkpoint::hasTransition));
  }

  static Set<Checkpoint> matching(Predicate<Checkpoint> predicate) {
    Set<Checkpoint> result = EnumSet.noneOf(Checkpoint.class);
    for (Checkpoint checkpoint : Checkpoint.values()) {
      if (predicate.test(checkpoint)) {
        result.add(checkpoint);
      }
    }
    return result;
  }
}
