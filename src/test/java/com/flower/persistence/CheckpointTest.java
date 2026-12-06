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
  @Test
  void mirrorsEventTypesExceptBetweenStepAndTransit() {
    for (EventType eventType : EventType.values()) {
      Checkpoint checkpoint = Checkpoint.of(eventType);
      if (eventType == EventType.AFTER_EXEC || eventType == EventType.BEFORE_TRANSIT) {
        assertNull(checkpoint, eventType.name());
      } else {
        assertSame(eventType, checkpoint.eventType(), eventType.name());
        assertEquals(eventType.name(), checkpoint.name());
      }
    }
    assertEquals(EventType.values().length - 2, Checkpoint.values().length);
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
            Checkpoint.BEFORE_EXEC,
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
