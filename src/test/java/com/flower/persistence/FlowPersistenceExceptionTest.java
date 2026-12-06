package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.engine.FlowerId;
import java.io.IOException;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

public class FlowPersistenceExceptionTest {
  final FlowerId flowId = new FlowerId();
  final IOException storeError = new IOException("store down");
  final FlowPersistenceException saveFailed =
      new FlowPersistenceException(flowId, ResumePoint.AFTER_STEP, "write failed", storeError);

  @Test
  void carriesFlowIdResumePointAndCause() {
    assertSame(flowId, saveFailed.flowId());
    assertEquals(ResumePoint.AFTER_STEP, saveFailed.resumePoint());
    assertSame(storeError, saveFailed.getCause());
    assertTrue(saveFailed.getMessage().contains(flowId.toString()));
    assertTrue(saveFailed.getMessage().contains("AFTER_STEP"));
  }

  @Test
  void foundDirectly() {
    assertTrue(FlowPersistenceException.isCause(saveFailed));
    assertSame(saveFailed, FlowPersistenceException.find(saveFailed));
  }

  @Test
  void foundInCauses() {
    Throwable wrapped = new CompletionException(new RuntimeException(saveFailed));
    assertTrue(FlowPersistenceException.isCause(wrapped));
    assertSame(saveFailed, FlowPersistenceException.find(wrapped));
  }

  @Test
  void foundInSuppressed() {
    RuntimeException flowException = new RuntimeException("step failed");
    flowException.addSuppressed(new IllegalStateException(saveFailed));
    assertTrue(FlowPersistenceException.isCause(flowException));
    assertSame(saveFailed, FlowPersistenceException.find(flowException));
  }

  @Test
  void notFoundInOtherFailures() {
    assertFalse(FlowPersistenceException.isCause(null));
    assertFalse(FlowPersistenceException.isCause(new RuntimeException(storeError)));
    assertNull(FlowPersistenceException.find(new RuntimeException("step failed")));
  }

  @Test
  void survivesCycles() {
    RuntimeException a = new RuntimeException("a");
    RuntimeException b = new RuntimeException("b", a);
    a.addSuppressed(b);
    assertFalse(FlowPersistenceException.isCause(a));
  }
}
