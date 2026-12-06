package com.flower.persistence;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * A saved Flow: its state, the {@link ResumePoint} it was saved at, and the states of its EventProfiles.
 * Saved at {@link ResumePoint#FINISHED} / {@link ResumePoint#FAILED}, it's the Flow's final record.
 *
 * <p>Ownership and other store bookkeeping are not part of it.
 */
public final class FlowCheckpoint {
  private final String flowId;
  private final ResumePoint resumePoint;
  @Nullable private final String step;
  @Nullable private final String nextStep;
  @Nullable private final Instant executeAt;
  @Nullable private final String error;
  private final StateRecord flowState;
  private final Map<String, byte[]> eventProfileStates;

  private FlowCheckpoint(
      String flowId,
      ResumePoint resumePoint,
      @Nullable String step,
      @Nullable String nextStep,
      @Nullable Instant executeAt,
      @Nullable String error,
      StateRecord flowState,
      Map<String, byte[]> eventProfileStates) {
    this.flowId = Objects.requireNonNull(flowId);
    this.resumePoint = Objects.requireNonNull(resumePoint);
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
   * Saved after {@code BEFORE_FLOW}: the Flow has started.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param flowState the Flow's state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint created(
      String flowId, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(flowId, ResumePoint.CREATED, null, null, null, null, flowState, eventProfileStates);
  }

  /**
   * Saved after {@code BEFORE_STEP_ITERATION}: an iteration of {@code step} is about to run.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param step the Step about to run
   * @param flowState the Flow's state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint beforeStep(
      String flowId, String step, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(
        flowId, ResumePoint.BEFORE_STEP, Objects.requireNonNull(step), null, null, null, flowState,
        eventProfileStates);
  }

  /**
   * Saved after {@code AFTER_STEP_ITERATION}: an iteration of {@code step} is done, and its Transition to
   * {@code nextStep} is decided. {@code nextStep} may be {@code step} itself.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param step the Step whose iteration is done
   * @param nextStep the next Step
   * @param executeAt when the Transition's delay ends; null - no delay
   * @param flowState the Flow's state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint afterStep(
      String flowId,
      String step,
      String nextStep,
      @Nullable Instant executeAt,
      StateRecord flowState,
      Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(
        flowId, ResumePoint.AFTER_STEP, Objects.requireNonNull(step), Objects.requireNonNull(nextStep),
        executeAt, null, flowState, eventProfileStates);
  }

  /**
   * Saved after {@code AFTER_STEP_ITERATION} of the last Step: its Transition is terminal, and the Flow
   * finishes once the Transition's delay ends.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param step the last Step, whose iteration is done
   * @param executeAt when the Transition's delay ends; null - no delay
   * @param flowState the Flow's state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint afterLastStep(
      String flowId,
      String step,
      @Nullable Instant executeAt,
      StateRecord flowState,
      Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(
        flowId, ResumePoint.AFTER_STEP, Objects.requireNonNull(step), null, executeAt, null, flowState,
        eventProfileStates);
  }

  /**
   * Saved after {@code AFTER_FLOW}: the Flow has finished. Final.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param flowState the Flow's final state
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint finished(
      String flowId, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(flowId, ResumePoint.FINISHED, null, null, null, null, flowState, eventProfileStates);
  }

  /**
   * Saved after {@code FLOW_EXCEPTION}: the Flow has failed. Final.
   *
   * @param flowId serialized {@code FlowId}, see {@code FlowerIdSerializer}
   * @param error the Flow's exception, as text
   * @param flowState the Flow's state when it failed
   * @param eventProfileStates serialized EventProfile states by EventProfile name
   * @return checkpoint
   */
  public static FlowCheckpoint failed(
      String flowId, String error, StateRecord flowState, Map<String, byte[]> eventProfileStates) {
    return new FlowCheckpoint(
        flowId, ResumePoint.FAILED, null, null, null, Objects.requireNonNull(error), flowState,
        eventProfileStates);
  }

  /** Serialized {@code FlowId}, see {@code FlowerIdSerializer}. */
  public String flowId() {
    return flowId;
  }

  public ResumePoint resumePoint() {
    return resumePoint;
  }

  /**
   * The Step of the point: the Step about to run at {@link ResumePoint#BEFORE_STEP}, the Step whose iteration
   * is done at {@link ResumePoint#AFTER_STEP}. Null otherwise.
   */
  @Nullable
  public String step() {
    return step;
  }

  /**
   * {@link ResumePoint#AFTER_STEP} only: the next Step, which may be {@link #step} itself; null for a
   * terminal Transition.
   */
  @Nullable
  public String nextStep() {
    return nextStep;
  }

  /** True if saved after the last Step's iteration: its Transition is terminal, the Flow finishes. */
  public boolean isTerminal() {
    return resumePoint == ResumePoint.AFTER_STEP && nextStep == null;
  }

  /**
   * {@link ResumePoint#AFTER_STEP} only: true if the Flow leaves {@link #step} (to a different Step, or
   * terminal), so {@code AFTER_STEP} fires on resume.
   */
  public boolean leavesStep() {
    return resumePoint == ResumePoint.AFTER_STEP && !Objects.equals(step, nextStep);
  }

  /** {@link ResumePoint#AFTER_STEP} only: when the Transition's delay ends, null - no delay. */
  @Nullable
  public Instant executeAt() {
    return executeAt;
  }

  /** {@link ResumePoint#FAILED} only: the Flow's exception, as text. */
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
        || resumePoint != that.resumePoint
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
    return Objects.hash(flowId, resumePoint, step, nextStep, executeAt, error, flowState);
  }

  @Override
  public String toString() {
    return "FlowCheckpoint{" + flowId + ", " + resumePoint + ", step=" + step + ", nextStep=" + nextStep + ", executeAt=" + executeAt
        + (error == null ? "" : ", error") + ", " + flowState + ", eventProfiles=" + eventProfileStates.keySet()
        + "}";
  }
}
