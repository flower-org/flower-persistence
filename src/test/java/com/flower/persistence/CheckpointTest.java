package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.EventType;
import org.junit.jupiter.api.Test;

public class CheckpointTest {
  @Test
  void eachCheckpointFollowsItsEvent() {
    assertEquals(EventType.BEFORE_FLOW, Checkpoint.CREATED.eventType());
    assertEquals(EventType.BEFORE_STEP_ITERATION, Checkpoint.BEFORE_STEP.eventType());
    assertEquals(EventType.AFTER_STEP_ITERATION, Checkpoint.AFTER_STEP.eventType());
    assertEquals(EventType.AFTER_FLOW, Checkpoint.FINISHED.eventType());
    assertEquals(EventType.FLOW_EXCEPTION, Checkpoint.FAILED.eventType());
  }

  @Test
  void onlyFinishedAndFailedAreFinal() {
    assertTrue(Checkpoint.FINISHED.isFinal());
    assertTrue(Checkpoint.FAILED.isFinal());
    assertFalse(Checkpoint.CREATED.isFinal());
    assertFalse(Checkpoint.BEFORE_STEP.isFinal());
    assertFalse(Checkpoint.AFTER_STEP.isFinal());
  }
}
