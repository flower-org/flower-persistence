package com.flower.persistence;

import com.flower.anno.di.DisableDefaultDependencyInjection;
import com.flower.anno.di.Inject;
import com.flower.anno.event.Concurrency;
import com.flower.anno.event.EventFunction;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.anno.params.common.In;
import com.flower.anno.params.events.EventInfo;
import com.flower.anno.params.events.EventProfileStates;
import com.flower.anno.params.events.FlowException;
import com.flower.anno.params.events.FlowInfo;
import com.flower.anno.params.events.FlowState;
import com.flower.anno.params.events.StepInfo;
import com.flower.anno.params.events.TransitionInfo;
import com.flower.conf.FlowInfoPrm;
import com.flower.conf.StepInfoPrm;
import com.flower.conf.Transition;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import javax.annotation.Nullable;

/**
 * Saves {@link com.flower.persistence.anno.Persistent} Flows at their {@link Checkpoint}s. Registered by {@link
 * FlowerPersistence#install} as a default EventProfile; it does nothing for Flows that aren't {@code @Persistent}.
 * The store and checkpoints are injected from the engine's {@link PersistenceDependencies} (Flower's Dependency
 * Injection), only from it: default DI profiles are disabled, so the application's can't collide with them.
 *
 * <p>Each save is a FINALIZER with {@code finalizerPriority = LAST}, so it runs after all other blocking Event
 * Functions of its Event. It reads the whole Flow ({@code @FlowState}, {@code @EventProfileStates}), serializes
 * it synchronously into a {@link FlowCheckpoint}, then returns the store's write, which the Flow waits for.
 * There's one save function per kind of checkpoint data, since {@code @StepInfo}, {@code @TransitionInfo} and
 * {@code @FlowException} are each allowed only in some Events.
 *
 * <p>A failed save fails the Flow, in one of two ways:
 *
 * <ul>
 *   <li>the store failed: {@link FlowPersistenceException}. Persistence is unavailable, but the Flow itself is
 *       fine: it's marked as not savable (later saves fail without writing), its {@code FLOW_EXCEPTION} isn't
 *       saved, and the store keeps its last good checkpoint, for the Flow to continue from;
 *   <li>its state couldn't be serialized: {@link FlowSerializationException}. A bug, which retrying can't fix:
 *       the Flow fails like on any other error, and at {@code FLOW_EXCEPTION} it's marked failed in the store
 *       ({@link FlowStore#fail}, no serializer involved), so it isn't resumed.
 * </ul>
 *
 * <p>See docs/persistence.md, "Saving: the persistence EventProfile" and "Failed saves".
 */
@EventProfileContainer(name = PersistenceProfile.NAME)
@Inject(PersistenceDependencies.class)
@DisableDefaultDependencyInjection(all = true)
@SuppressWarnings("NullAway.Init")
public final class PersistenceProfile {
  /** EventProfile name. */
  public static final String NAME = "flower.Persistence";

  /** Where Flows are saved; injected, not Flow data. */
  @State(init = Init.INJECTED) FlowStore flowStore;

  /** Which checkpoints are saved; injected, not Flow data. */
  @State(init = Init.INJECTED) Set<Checkpoint> checkpoints;

  /** Store version of this Flow's last save; 0 - not saved yet. */
  @State final AtomicLong storeVersion = new AtomicLong();

  /** Set when the store fails to save this Flow: it isn't saved again on this executor. */
  @State final AtomicBoolean notSavable = new AtomicBoolean();

  PersistenceProfile() {}

  // ---------------- Saves, one per kind of checkpoint data ----------------

  @EventFunction(
      types = {EventType.BEFORE_FLOW, EventType.AFTER_FLOW},
      concurrency = Concurrency.FINALIZER,
      finalizerPriority = EventFunction.LAST)
  static CompletableFuture<Void> saveFlow(
      @EventInfo EventType event,
      @FlowInfo FlowInfoPrm flow,
      @FlowState Object flowState,
      @EventProfileStates Map<Class<?>, Object> eventProfileStates,
      @In FlowStore flowStore,
      @In Set<Checkpoint> checkpoints,
      @In AtomicLong storeVersion,
      @In AtomicBoolean notSavable) {
    return save(
        event, flow, flowState, eventProfileStates, flowStore, checkpoints, storeVersion, notSavable,
        (parts) -> event == EventType.BEFORE_FLOW
            ? FlowCheckpoint.beforeFlow(parts.flowId, parts.flowState, parts.eventProfileStates)
            : FlowCheckpoint.afterFlow(parts.flowId, parts.flowState, parts.eventProfileStates),
        null);
  }

  @EventFunction(
      types = {EventType.BEFORE_STEP, EventType.BEFORE_STEP_ITERATION},
      concurrency = Concurrency.FINALIZER,
      finalizerPriority = EventFunction.LAST)
  static CompletableFuture<Void> saveAtStep(
      @EventInfo EventType event,
      @FlowInfo FlowInfoPrm flow,
      @StepInfo StepInfoPrm step,
      @FlowState Object flowState,
      @EventProfileStates Map<Class<?>, Object> eventProfileStates,
      @In FlowStore flowStore,
      @In Set<Checkpoint> checkpoints,
      @In AtomicLong storeVersion,
      @In AtomicBoolean notSavable) {
    return save(
        event, flow, flowState, eventProfileStates, flowStore, checkpoints, storeVersion, notSavable,
        (parts) -> FlowCheckpoint.atStep(
            parts.at, parts.flowId, step.stepName(), parts.flowState, parts.eventProfileStates),
        null);
  }

  @EventFunction(
      types = {EventType.AFTER_TRANSIT, EventType.AFTER_STEP_ITERATION, EventType.AFTER_STEP},
      concurrency = Concurrency.FINALIZER,
      finalizerPriority = EventFunction.LAST)
  static CompletableFuture<Void> saveWithTransition(
      @EventInfo EventType event,
      @FlowInfo FlowInfoPrm flow,
      @StepInfo StepInfoPrm step,
      @TransitionInfo Transition transition,
      @FlowState Object flowState,
      @EventProfileStates Map<Class<?>, Object> eventProfileStates,
      @In FlowStore flowStore,
      @In Set<Checkpoint> checkpoints,
      @In AtomicLong storeVersion,
      @In AtomicBoolean notSavable) {
    return save(
        event, flow, flowState, eventProfileStates, flowStore, checkpoints, storeVersion, notSavable,
        (parts) -> FlowCheckpoint.withTransition(
            parts.at,
            parts.flowId,
            step.stepName(),
            transition.isTerminal() ? null : transition.stepName(),
            executeAt(transition.delay()),
            parts.flowState,
            parts.eventProfileStates),
        null);
  }

  @EventFunction(
      types = EventType.FLOW_EXCEPTION,
      concurrency = Concurrency.FINALIZER,
      finalizerPriority = EventFunction.LAST)
  static CompletableFuture<Void> saveFailure(
      @EventInfo EventType event,
      @FlowInfo FlowInfoPrm flow,
      @FlowException Throwable flowException,
      @FlowState Object flowState,
      @EventProfileStates Map<Class<?>, Object> eventProfileStates,
      @In FlowStore flowStore,
      @In Set<Checkpoint> checkpoints,
      @In AtomicLong storeVersion,
      @In AtomicBoolean notSavable) {
    // Persistence unavailable isn't a Flow failure: the Flow continues from its last good checkpoint
    if (notSavable.get() || FlowPersistenceException.isCause(flowException)) {
      return CompletableFuture.completedFuture(null);
    }
    // Any other failure, a FlowSerializationException included, is final; saved without state if need be
    return save(
        event, flow, flowState, eventProfileStates, flowStore, checkpoints, storeVersion, notSavable,
        (parts) -> FlowCheckpoint.flowException(
            parts.flowId, flowException.toString(), parts.flowState, parts.eventProfileStates),
        flowException);
  }

  // ---------------- Common ----------------

  /** What every checkpoint holds, already serialized. */
  static final class Parts {
    final Checkpoint at;
    final String flowId;
    final StateRecord flowState;
    final Map<String, byte[]> eventProfileStates;

    Parts(Checkpoint at, String flowId, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
      this.at = at;
      this.flowId = flowId;
      this.flowState = flowState;
      this.eventProfileStates = eventProfileStates;
    }
  }

  /**
   * Saves the Flow at the checkpoint of {@code event}, if configured and the Flow is {@code @Persistent}.
   *
   * <p>Fails with {@link FlowSerializationException} if the Flow can't be serialized (a bug: the Flow fails, and
   * isn't retried), or with {@link FlowPersistenceException} if the store fails (persistence unavailable: the
   * Flow continues from its last checkpoint, and isn't saved again here).
   *
   * @param failure the Flow's exception, at {@code FLOW_EXCEPTION} only: then, if the state can't be serialized,
   *     the Flow is marked failed in the store ({@link FlowStore#fail}), without any serializer
   */
  static CompletableFuture<Void> save(
      EventType event,
      FlowInfoPrm flow,
      Object flowState,
      Map<Class<?>, Object> eventProfileStates,
      FlowStore flowStore,
      Set<Checkpoint> checkpoints,
      AtomicLong storeVersion,
      AtomicBoolean notSavable,
      Function<Parts, FlowCheckpoint> checkpoint,
      @Nullable Throwable failure) {
    Checkpoint at = Objects.requireNonNull(Checkpoint.of(event), () -> "Not a checkpoint: " + event);
    if (!checkpoints.contains(at)) {
      return CompletableFuture.completedFuture(null);
    }
    PersistentStateMapping flowMapping = null;
    RuntimeException mappingError = null;
    try {
      flowMapping = PersistentStateMapping.of(flow.flowType());
      if (flowMapping == null) {
        return CompletableFuture.completedFuture(null);
      }
    } catch (RuntimeException e) {
      // Only @Persistent types have a mapping to fail: the Flow is meant to be saved
      mappingError = e;
    }
    if (notSavable.get()) {
      return CompletableFuture.failedFuture(
          new FlowPersistenceException(flow.flowId(), at, "an earlier save of this Flow failed", null));
    }

    // Serialized synchronously, before the Flow moves on
    String flowId = flow.flowId().toString();
    byte[] bytes = null;
    String failedWith = null;
    try {
      if (mappingError != null) {
        throw mappingError;
      }
      PersistentStateMapping mapping = Objects.requireNonNull(flowMapping);
      Map<String, byte[]> profiles = new LinkedHashMap<>();
      for (Map.Entry<Class<?>, Object> entry : eventProfileStates.entrySet()) {
        PersistentStateMapping profileMapping = PersistentStateMapping.of(entry.getKey());
        if (profileMapping != null) {
          profiles.put(
              PersistentStateMapping.eventProfileName(entry.getKey()),
              profileMapping.serializer().serializeState(profileMapping.capture(entry.getValue())));
        }
      }
      Parts parts = new Parts(at, flowId, mapping.capture(flowState), profiles);
      bytes = mapping.serializer().serializeCheckpoint(checkpoint.apply(parts));
    } catch (RuntimeException e) {
      // A bug, not persistence being unavailable: not marked as not savable, so FLOW_EXCEPTION is still saved
      FlowSerializationException serializationError =
          new FlowSerializationException(
              flow.flowId(),
              at,
              mappingError != null ? "invalid persistence annotations" : "serialization failed",
              e);
      if (failure == null) {
        return CompletableFuture.failedFuture(serializationError);
      }
      // At FLOW_EXCEPTION: the Flow failed, and can't be saved with its state; mark it failed in the store,
      // without any serializer (which may be the broken part), so it's final and never resumed
      failedWith = failure + " (state not saved: " + e + ")";
    }

    long expectedVersion = storeVersion.get();
    CompletableFuture<Long> write;
    try {
      write =
          bytes != null
              ? flowStore.save(flowId, flow.flowName(), expectedVersion, bytes)
              : flowStore.fail(flowId, flow.flowName(), expectedVersion, Objects.requireNonNull(failedWith));
    } catch (RuntimeException e) {
      write = CompletableFuture.failedFuture(e);
    }
    return write.handle(
        (version, writeError) -> {
          Throwable error = writeError;
          if (error == null && (version == null || version != expectedVersion + 1)) {
            error = new IllegalStateException(
                String.format("Store returned version %s, expected %d", version, expectedVersion + 1));
          }
          if (error != null) {
            notSavable.set(true);
            Throwable cause =
                error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            throw new CompletionException(
                new FlowPersistenceException(flow.flowId(), at, "the store failed", cause));
          }
          storeVersion.set(expectedVersion + 1);
          return null;
        });
  }

  @Nullable
  static Instant executeAt(@Nullable Duration delay) {
    return delay == null ? null : Instant.now().plus(delay);
  }
}
