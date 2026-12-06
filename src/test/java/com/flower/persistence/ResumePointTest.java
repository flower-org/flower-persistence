package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.EventType;
import org.junit.jupiter.api.Test;

public class ResumePointTest {
  @Test
  void eachResumePointFollowsItsEvent() {
    assertEquals(EventType.BEFORE_FLOW, ResumePoint.CREATED.eventType());
    assertEquals(EventType.BEFORE_STEP_ITERATION, ResumePoint.BEFORE_STEP.eventType());
    assertEquals(EventType.AFTER_STEP_ITERATION, ResumePoint.AFTER_STEP.eventType());
    assertEquals(EventType.AFTER_FLOW, ResumePoint.FINISHED.eventType());
    assertEquals(EventType.FLOW_EXCEPTION, ResumePoint.FAILED.eventType());
  }

  @Test
  void onlyFinishedAndFailedAreFinal() {
    assertTrue(ResumePoint.FINISHED.isFinal());
    assertTrue(ResumePoint.FAILED.isFinal());
    assertFalse(ResumePoint.CREATED.isFinal());
    assertFalse(ResumePoint.BEFORE_STEP.isFinal());
    assertFalse(ResumePoint.AFTER_STEP.isFinal());
  }
}
