package com.flower.persistence;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * A saved Flow: its state, the {@link Checkpoint} it was saved at, and the states of its EventProfiles.
 * Saved at {@link Checkpoint#AFTER_FLOW} / {@link Checkpoint#FLOW_EXCEPTION}, it's the Flow's final record.
 *
 * <p>Ownership and other store bookkeeping are not part of it.
 */
public final class FlowCheckpoint {
  private final String flowId;
  private final Checkpoint at;
  @Nullable private final String step;
  @Nullable private final String nextStep;
  @Nullable private final Instant executeAt;
  @Nullable private final String error;
  private final StateRecord flowState;
  private final Map<String, byte[]> eventProfileStates;

  private FlowCheckpoint(
      String flowId,
      Checkpoint at,
      @Nullable String step,
      @Nullable String nextStep,
      @Nullable Instant executeAt,
      @Nullable String error,
      StateRecord flowState,
      Map<String, byte[]> eventProfileStates) {
    this.flowId = Objects.requireNonNull(flowId);
    this.at = Objects.requireNonNull(at);
    this.step = step;
    this.nextStep = nextStep;
    this.executeAt = executeAt;
    this.error = error;
    this.flowState = Objects.requireNonNull(flowState);
    for (Map.Entry<String, byte[]> entry : eventProfileStates.entrySet()) {
      Objects.requireNonNull(entry.getValue(), () -> "State of EventProfile [" + entry.getKey() + "] is null");
    }
    this.eventProfileStates = Collections.unmodifiableMap(new LinkedHashMap<>(eventProfileStates));
  }

  /**
   * Saved at {@link Checkpoint#BEFORE_FLOW}: the Flow has started.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param flowState the Flow's state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint beforeFlow(
      String flowId, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(
        flowId, Checkpoint.BEFORE_FLOW, null, null, null, null, flowState, eventProfileStates);
  }

  /**
   * Saved at a checkpoint that holds only the Step: {@link Checkpoint#BEFORE_STEP},
   * {@link Checkpoint#BEFORE_STEP_ITERATION} or {@link Checkpoint#BEFORE_EXEC}.
   *
   * @param at the checkpoint
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param step the current Step
   * @param flowState the Flow's state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   * @throws IllegalArgumentException if {@code at} isn't one of the above
   */
  public static FlowCheckpoint atStep(
      Checkpoint at, String flowId, String step, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    if (!at.hasStep() || at.hasTransition()) {
      throw new IllegalArgumentException("Checkpoint " + at + " doesn't hold just a Step");
    }
    return new FlowCheckpoint(
        flowId, at, Objects.requireNonNull(step), null, null, null, flowState, eventProfileStates);
  }

  /**
   * Saved at a checkpoint that holds the Step and its decided Transition: {@link Checkpoint#AFTER_TRANSIT},
   * {@link Checkpoint#AFTER_STEP_ITERATION} or {@link Checkpoint#AFTER_STEP}. The Transition's delay hasn't
   * started yet at any of them.
   *
   * @param at the checkpoint
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param step the current Step
   * @param nextStep the Transition's next Step, which may be {@code step} itself (except at
   *     {@code AFTER_STEP}, which fires only when the Flow leaves the Step); null for a terminal Transition
   * @param executeAt when the Transition's delay ends; null - no delay
   * @param flowState the Flow's state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   * @throws IllegalArgumentException if {@code at} isn't one of the above, or is {@code AFTER_STEP} and
   *     {@code nextStep} is {@code step}
   */
  public static FlowCheckpoint withTransition(
      Checkpoint at,
      String flowId,
      String step,
      @Nullable String nextStep,
      @Nullable Instant executeAt,
      StateRecord flowState,
      Map<String, byte[]> eventProfileStates) {
    if (!at.hasTransition()) {
      throw new IllegalArgumentException("Checkpoint " + at + " doesn't hold a Transition");
    }
    if (at == Checkpoint.AFTER_STEP && step.equals(nextStep)) {
      throw new IllegalArgumentException(
          "Checkpoint " + at + " needs a Transition that leaves Step [" + step + "]");
    }
    return new FlowCheckpoint(
        flowId, at, Objects.requireNonNull(step), nextStep, executeAt, null, flowState, eventProfileStates);
  }

  /**
   * Saved at {@link Checkpoint#AFTER_FLOW}: the Flow has finished. Final.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param flowState the Flow's final state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint afterFlow(
      String flowId, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(
        flowId, Checkpoint.AFTER_FLOW, null, null, null, null, flowState, eventProfileStates);
  }

  /**
   * Saved at {@link Checkpoint#FLOW_EXCEPTION}: the Flow has failed. Final.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param error the Flow's exception, as text
   * @param flowState the Flow's state when it failed
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint flowException(
      String flowId, String error, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(
        flowId, Checkpoint.FLOW_EXCEPTION, null, null, null, Objects.requireNonNull(error), flowState,
        eventProfileStates);
  }

  /** Serialized {@code FlowId}, see {@code FlowerIdSerializer}. */
  public String flowId() {
    return flowId;
  }

  public Checkpoint at() {
    return at;
  }

  /** The current Step, at checkpoints that hold it ({@link Checkpoint#hasStep()}). Null otherwise. */
  @Nullable
  public String step() {
    return step;
  }

  /**
   * At checkpoints that hold a Transition ({@link Checkpoint#hasTransition()}): the next Step, which may be
   * {@link #step} itself; null for a terminal Transition. Null otherwise.
   */
  @Nullable
  public String nextStep() {
    return nextStep;
  }

  /** True if the checkpoint holds a terminal Transition: the Flow finishes once its delay ends. */
  public boolean isTerminal() {
    return at.hasTransition() && nextStep == null;
  }

  /**
   * True if the checkpoint holds a Transition that leaves {@link #step}: to a different Step, or terminal.
   * Resuming from {@link Checkpoint#AFTER_TRANSIT} or {@link Checkpoint#AFTER_STEP_ITERATION} then fires
   * {@code AFTER_STEP}; at {@link Checkpoint#AFTER_STEP} it has already fired.
   */
  public boolean leavesStep() {
    return at.hasTransition() && !Objects.equals(step, nextStep);
  }

  /**
   * At checkpoints that hold a Transition: when the Transition's delay ends; null - no delay, or no
   * Transition.
   */
  @Nullable
  public Instant executeAt() {
    return executeAt;
  }

  /** {@link Checkpoint#FLOW_EXCEPTION} only: the Flow's exception, as text. */
  @Nullable
  public String error() {
    return error;
  }

  public StateRecord flowState() {
    return flowState;
  }

  /** Serialized EventProfile states by EventProfile name, each by that EventProfile's serializer. */
  public Map<String, byte[]> eventProfileStates() {
    return eventProfileStates;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof FlowCheckpoint)) return false;
    FlowCheckpoint that = (FlowCheckpoint) o;
    if (!flowId.equals(that.flowId)
        || at != that.at
        || !Objects.equals(step, that.step)
        || !Objects.equals(nextStep, that.nextStep)
        || !Objects.equals(executeAt, that.executeAt)
        || !Objects.equals(error, that.error)
        || !flowState.equals(that.flowState)
        || !eventProfileStates.keySet().equals(that.eventProfileStates.keySet())) {
      return false;
    }
    for (Map.Entry<String, byte[]> entry : eventProfileStates.entrySet()) {
      if (!Arrays.equals(entry.getValue(), that.eventProfileStates.get(entry.getKey()))) return false;
    }
    return true;
  }

  @Override
  public int hashCode() {
    return Objects.hash(flowId, at, step, nextStep, executeAt, error, flowState);
  }

  @Override
  public String toString() {
    return "FlowCheckpoint{" + flowId + ", " + at + ", step=" + step + ", nextStep=" + nextStep + ", executeAt=" + executeAt
        + (error == null ? "" : ", error") + ", " + flowState + ", eventProfiles=" + eventProfileStates.keySet()
        + "}";
  }
}
