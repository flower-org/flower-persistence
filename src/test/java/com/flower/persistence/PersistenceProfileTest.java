package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.InOut;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowFuture;
import com.flower.conf.FlowerEngine;
import com.flower.conf.InOutPrm;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.Persistent;
import com.flower.persistence.json.JsonStateSerializer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

public class PersistenceProfileTest {
  static final JsonStateSerializer JSON = new JsonStateSerializer();

  /** An in-memory store that keeps every saved checkpoint, decoded, and can fail the n-th save. */
  static class RecordingStore extends InMemoryFlowStore {
    final List<FlowCheckpoint> saved = Collections.synchronizedList(new ArrayList<>());
    /** Errors of Flows marked failed with fail(...). */
    final List<String> failures = Collections.synchronizedList(new ArrayList<>());
    final int failOnSave;

    RecordingStore(int failOnSave) {
      this.failOnSave = failOnSave;
    }

    @Override
    public CompletableFuture<Long> save(String flowId, String flowTypeName, long expectedVersion, byte[] checkpoint) {
      if (saved.size() + 1 == failOnSave) {
        return CompletableFuture.failedFuture(new IllegalStateException("store down"));
      }
      saved.add(JSON.deserializeCheckpoint(checkpoint));
      return super.save(flowId, flowTypeName, expectedVersion, checkpoint);
    }

    @Override
    public CompletableFuture<Long> fail(String flowId, String flowTypeName, long expectedVersion, String error) {
      failures.add(error);
      return super.fail(flowId, flowTypeName, expectedVersion, error);
    }

    List<Checkpoint> points() {
      List<Checkpoint> points = new ArrayList<>();
      for (FlowCheckpoint checkpoint : saved) {
        points.add(checkpoint.at());
      }
      return points;
    }
  }

  static void withFlower(RecordingStore store, Set<Checkpoint> checkpoints, Consumer<FlowerEngine> test) {
    FlowerEngine flower = new Flower();
    try {
      FlowerPersistence.install(flower, store, checkpoints);
      flower.registerFlow(
          PP_OrderFlow.class, PP_PlainFlow.class, PP_FailingFlow.class, PP_BadValueFlow.class,
          PP_BrokenSerializerFlow.class);
      flower.registerEventProfile(PP_Counter.class);
      flower.registerEventProfile(PP_Metrics.class);
      flower.initialize();
      test.accept(flower);
    } finally {
      flower.shutdownScheduler();
    }
  }

  static <T> FlowFuture<T> run(FlowerEngine flower, Class<T> type, T flow) {
    return flower.getFlowExec(type).runFlow(flow);
  }

  static String text(@Nullable byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  @Test
  void savesAtTheDefaultCheckpoints() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, FlowerPersistence.DEFAULT_CHECKPOINTS, flower -> {
      FlowFuture<PP_OrderFlow> future = run(flower, PP_OrderFlow.class, new PP_OrderFlow());
      join(future);

      assertEquals(
          List.of(Checkpoint.BEFORE_FLOW, Checkpoint.AFTER_STEP_ITERATION, Checkpoint.AFTER_STEP_ITERATION,
              Checkpoint.AFTER_FLOW),
          store.points());
      String flowId = future.getFlowId().toString();
      for (FlowCheckpoint checkpoint : store.saved) {
        assertEquals(flowId, checkpoint.flowId());
        assertEquals("PP_Order", checkpoint.flowState().header().typeName());
      }

      // first -> second, then second -> terminal after a delay
      FlowCheckpoint first = store.saved.get(1);
      assertEquals("first", first.step());
      assertEquals("second", first.nextStep());
      assertNull(first.executeAt());
      assertEquals("1", text(first.flowState().field("attempts")));
      FlowCheckpoint last = store.saved.get(2);
      assertEquals("second", last.step());
      assertTrue(last.isTerminal());
      assertNotNull(last.executeAt());

      // Only @Persistent EventProfiles are saved; the counter's SYNCHRONIZED update is already in
      assertEquals(Set.of("PP_Counter"), first.eventProfileStates().keySet());
      StateRecord counter = JSON.deserializeState(first.eventProfileStates().get("PP_Counter"));
      assertEquals("1", text(counter.field("steps")));
      assertFalse(first.flowState().hasField("cache"));

      assertEquals(4, store.get(flowId).orElseThrow().version());
    });
  }

  @Test
  void savesAtEveryConfiguredCheckpoint() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, EnumSet.allOf(Checkpoint.class), flower -> {
      join(run(flower, PP_OrderFlow.class, new PP_OrderFlow()));

      List<Checkpoint> step =
          List.of(Checkpoint.BEFORE_STEP, Checkpoint.BEFORE_STEP_ITERATION, Checkpoint.AFTER_TRANSIT, Checkpoint.AFTER_STEP_ITERATION, Checkpoint.AFTER_STEP);
      List<Checkpoint> expected = new ArrayList<>();
      expected.add(Checkpoint.BEFORE_FLOW);
      expected.addAll(step);
      expected.addAll(step);
      expected.add(Checkpoint.AFTER_FLOW);
      assertEquals(expected, store.points());
    });
  }

  @Test
  void savesNothingWhenNoCheckpointIsConfigured() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, Set.of(), flower -> {
      join(run(flower, PP_OrderFlow.class, new PP_OrderFlow()));
      assertEquals(List.of(), store.points());
    });
  }

  @Test
  void nonPersistentFlowsAreNotSaved() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, EnumSet.allOf(Checkpoint.class), flower -> {
      join(run(flower, PP_PlainFlow.class, new PP_PlainFlow()));
      assertEquals(List.of(), store.points());
    });
  }

  @Test
  void aFailedFlowIsSavedAtFlowException() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, FlowerPersistence.DEFAULT_CHECKPOINTS, flower -> {
      FlowFuture<PP_FailingFlow> future = run(flower, PP_FailingFlow.class, new PP_FailingFlow());
      assertThrows(ExecutionException.class, () -> future.getFuture().get());

      assertEquals(List.of(Checkpoint.BEFORE_FLOW, Checkpoint.FLOW_EXCEPTION), store.points());
      assertTrue(store.saved.get(1).error().contains("boom"), store.saved.get(1).error());
    });
  }

  @Test
  void aFailedSaveFailsTheFlowAndIsNotSavedAsAFailure() {
    RecordingStore store = new RecordingStore(2);
    withFlower(store, FlowerPersistence.DEFAULT_CHECKPOINTS, flower -> {
      FlowFuture<PP_OrderFlow> future = run(flower, PP_OrderFlow.class, new PP_OrderFlow());
      ExecutionException e = assertThrows(ExecutionException.class, () -> future.getFuture().get());

      FlowPersistenceException persistence = FlowPersistenceException.find(e);
      assertNotNull(persistence, String.valueOf(e));
      assertEquals(Checkpoint.AFTER_STEP_ITERATION, persistence.at());
      // The store keeps the last good checkpoint; the failed save isn't recorded as a Flow failure
      assertEquals(List.of(Checkpoint.BEFORE_FLOW), store.points());
      assertEquals(1, store.get(future.getFlowId().toString()).orElseThrow().version());
    });
  }

  /** A store that completes saves with a fixed (wrong) version. */
  static final class WrongVersionStore extends RecordingStore {
    @Nullable final Long version;

    WrongVersionStore(@Nullable Long version) {
      super(0);
      this.version = version;
    }

    @Override
    public CompletableFuture<Long> save(String flowId, String flowTypeName, long expectedVersion, byte[] checkpoint) {
      saved.add(JSON.deserializeCheckpoint(checkpoint));
      return CompletableFuture.completedFuture(version);
    }
  }

  @Test
  void aStoreReturningAWrongVersionFailsTheSave() {
    for (Long version : Arrays.asList(null, 99L)) {
      WrongVersionStore store = new WrongVersionStore(version);
      withFlower(store, FlowerPersistence.DEFAULT_CHECKPOINTS, flower -> {
        FlowFuture<PP_OrderFlow> future = run(flower, PP_OrderFlow.class, new PP_OrderFlow());
        ExecutionException e = assertThrows(ExecutionException.class, () -> future.getFuture().get());
        FlowPersistenceException persistence = FlowPersistenceException.find(e);
        assertNotNull(persistence, String.valueOf(e));
        assertEquals(Checkpoint.BEFORE_FLOW, persistence.at());
        // Marked not savable: the failure isn't saved
        assertEquals(List.of(Checkpoint.BEFORE_FLOW), store.points());
      });
    }
  }

  @Test
  void invalidFlowAnnotationsFailInitialize() {
    FlowerEngine flower = new Flower();
    try {
      FlowerPersistence.install(flower, new RecordingStore(0));
      flower.registerFlow(PP_InvalidFlow.class);
      IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
      assertTrue(e.getMessage().contains("names no @State field"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  /** The safety net when the startup validator didn't run: persistence wired by hand, without install(). */
  @Test
  void invalidFlowAnnotationsFailTheFlowAndMarkItFailed_withoutStartupValidation() {
    RecordingStore store = new RecordingStore(0);
    FlowerEngine flower = new Flower();
    try {
      flower.registerDependencyInjectionProfile(
          PersistenceDependencies.class,
          new PersistenceDependencies(store, FlowerPersistence.DEFAULT_CHECKPOINTS));
      flower.registerEventProfile(PersistenceProfile.class, true);
      flower.registerFlow(PP_InvalidFlow.class);
      flower.initialize();

      FlowFuture<PP_InvalidFlow> future = run(flower, PP_InvalidFlow.class, new PP_InvalidFlow());
      ExecutionException e = assertThrows(ExecutionException.class, () -> future.getFuture().get());
      assertMarkedFailed(e, store, future, Checkpoint.BEFORE_FLOW, List.of(), 1);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void anUnserializableValueFailsTheFlowAndMarksItFailed() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, FlowerPersistence.DEFAULT_CHECKPOINTS, flower -> {
      FlowFuture<PP_BadValueFlow> future = run(flower, PP_BadValueFlow.class, new PP_BadValueFlow());
      ExecutionException e = assertThrows(ExecutionException.class, () -> future.getFuture().get());
      // Saved fine at BEFORE_FLOW (the field was null); the Step's value fails the next save, and the failure
      // replaces the BEFORE_FLOW checkpoint
      assertMarkedFailed(e, store, future, Checkpoint.AFTER_STEP_ITERATION, List.of(Checkpoint.BEFORE_FLOW), 2);
    });
  }

  @Test
  void aBrokenCheckpointSerializerStillMarksTheFlowFailed() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, FlowerPersistence.DEFAULT_CHECKPOINTS, flower -> {
      FlowFuture<PP_BrokenSerializerFlow> future =
          run(flower, PP_BrokenSerializerFlow.class, new PP_BrokenSerializerFlow());
      ExecutionException e = assertThrows(ExecutionException.class, () -> future.getFuture().get());
      // Works at BEFORE_FLOW, then breaks, also for FLOW_EXCEPTION: the failure needs no serializer
      assertMarkedFailed(e, store, future, Checkpoint.AFTER_STEP_ITERATION, List.of(Checkpoint.BEFORE_FLOW), 2);
    });
  }

  /**
   * A serialization bug fails the Flow like any other error (not as persistence being unavailable), and the Flow
   * is marked failed in the store, without any serializer, so it's final and never resumed.
   */
  static void assertMarkedFailed(
      ExecutionException e,
      RecordingStore store,
      FlowFuture<?> future,
      Checkpoint failedAt,
      List<Checkpoint> savedBefore,
      long version) {
    assertFalse(FlowPersistenceException.isCause(e), String.valueOf(e));
    FlowSerializationException serialization = findSerializationException(e);
    assertNotNull(serialization, String.valueOf(e));
    assertEquals(failedAt, serialization.at());

    assertEquals(savedBefore, store.points());
    assertEquals(1, store.failures.size());
    StoredFlow stored = store.get(future.getFlowId().toString()).orElseThrow();
    assertEquals(version, stored.version());
    assertNull(stored.checkpoint());
    assertTrue(stored.failure().contains("state not saved"), stored.failure());
  }

  @Nullable
  static FlowSerializationException findSerializationException(@Nullable Throwable t) {
    for (Throwable cause = t; cause != null; cause = cause.getCause()) {
      if (cause instanceof FlowSerializationException) {
        return (FlowSerializationException) cause;
      }
    }
    return null;
  }

  @Test
  void savedStateRestoresIntoAFreshFlow() {
    RecordingStore store = new RecordingStore(0);
    withFlower(store, FlowerPersistence.DEFAULT_CHECKPOINTS, flower -> {
      PP_OrderFlow flow = new PP_OrderFlow();
      flow.symbol = "ETH";
      join(run(flower, PP_OrderFlow.class, flow));

      FlowCheckpoint last = store.saved.get(store.saved.size() - 1);
      PP_OrderFlow restored = new PP_OrderFlow();
      PersistentStateMapping.of(PP_OrderFlow.class).restore(restored, last.flowState());
      assertEquals("ETH", restored.symbol);
      assertEquals(1, restored.attempts);
    });
  }

  static void join(FlowFuture<?> future) {
    try {
      future.getFuture().get();
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }
}

@FlowType(name = "PP_Order", firstStep = "first")
@EventProfiles({PP_Counter.class, PP_Metrics.class})
@Persistent
class PP_OrderFlow {
  @State @Persist String symbol = "BTC";
  @State @Persist int attempts;
  @State @Nullable String cache;

  @SimpleStepFunction
  static Transition first(@InOut InOutPrm<Integer> attempts, @StepRef Transition second) {
    attempts.setOutValue(attempts.getInValue() + 1);
    return second;
  }

  @SimpleStepFunction
  static Transition second(@Terminal Transition end) {
    return end.setDelay(Duration.ofMillis(5));
  }
}

@FlowType(firstStep = "first")
@EventProfiles({PP_Counter.class})
class PP_PlainFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PP_Failing", firstStep = "first")
@Persistent
class PP_FailingFlow {
  @SimpleStepFunction
  static Transition first() {
    throw new IllegalStateException("boom");
  }
}

/** Saved: counts Step iterations. */
@EventProfileContainer(name = "PP_Counter")
@Persistent
class PP_Counter {
  @State @Persist int steps;

  public PP_Counter() {}

  @EventFunction(types = EventType.AFTER_STEP_ITERATION, concurrency = Concurrency.SYNCHRONIZED)
  static void count(@InOut InOutPrm<Integer> steps) {
    steps.setOutValue(steps.getInValue() + 1);
  }
}

/** Not @Persistent: not saved. */
@EventProfileContainer(name = "PP_Metrics")
class PP_Metrics {
  public PP_Metrics() {}
}

/** @PersistField names no field: invalid persistence annotations. */
@FlowType(name = "PP_Invalid", firstStep = "first")
@Persistent(persist = {@com.flower.persistence.anno.PersistField(name = "missing")})
class PP_InvalidFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

/** Can't serialize anything: stands for a value its serializer can't handle. */
class PP_FailingFieldSerializer implements com.flower.persistence.FieldSerializer {
  @Override
  public byte[] serialize(Object value) {
    throw new IllegalArgumentException("can't serialize " + value);
  }

  @Override
  public Object deserialize(byte[] bytes, java.lang.reflect.Type fieldType) {
    throw new UnsupportedOperationException();
  }
}

@FlowType(name = "PP_BadValue", firstStep = "first")
@Persistent
class PP_BadValueFlow {
  @State @Persist(serializer = PP_FailingFieldSerializer.class) @Nullable String bad;

  @SimpleStepFunction
  static Transition first(@Out OutPrm<String> bad, @Terminal Transition end) {
    bad.setOutValue("x");
    return end;
  }
}

/** Serializes checkpoints at BEFORE_FLOW only, then breaks: stands for a buggy custom serializer. */
class PP_BrokenCheckpointSerializer extends JsonStateSerializer {
  @Override
  public byte[] serializeCheckpoint(FlowCheckpoint checkpoint) {
    if (checkpoint.at() != Checkpoint.BEFORE_FLOW) {
      throw new IllegalStateException("broken serializer");
    }
    return super.serializeCheckpoint(checkpoint);
  }
}

@FlowType(name = "PP_BrokenSerializer", firstStep = "first")
@Persistent(serializer = PP_BrokenCheckpointSerializer.class)
class PP_BrokenSerializerFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}
