package com.flower.persistence;

/**
 * Serializes state objects, configured per type with {@code @Persistent(serializer = ...)}.
 *
 * <ul>
 *   <li>{@link #serializeState}: combines the serialized fields of one state object (a Flow's or an
 *       EventProfile's) and its header into a single record;
 *   <li>{@link #serializeCheckpoint}: serializes a Flow's {@link FlowCheckpoint}: the Flow's state, where to
 *       resume, and the states of its EventProfiles, each already serialized by that EventProfile's own
 *       {@code StateSerializer}. Only called on the serializer of a Flow type.
 * </ul>
 *
 * <p>Works with bytes, so any format can be used; compression or encryption can be added by wrapping another
 * serializer. Implementations must be stateless (instances are shared) and have a no-arg constructor, to be
 * usable in {@code @Persistent}.
 */
public interface StateSerializer {
  /**
   * Serializes the fields of one state object.
   *
   * @param state header and serialized fields
   * @return serialized state
   */
  byte[] serializeState(StateRecord state);

  /**
   * Deserializes the fields of one state object.
   *
   * @param bytes state serialized by {@link #serializeState}
   * @return header and serialized fields
   * @throws IllegalArgumentException if the bytes are not a valid state record
   */
  StateRecord deserializeState(byte[] bytes);

  /**
   * Serializes a Flow checkpoint.
   *
   * @param checkpoint Flow checkpoint
   * @return serialized checkpoint
   */
  byte[] serializeCheckpoint(FlowCheckpoint checkpoint);

  /**
   * Deserializes a Flow checkpoint.
   *
   * @param bytes checkpoint serialized by {@link #serializeCheckpoint}
   * @return Flow checkpoint
   * @throws IllegalArgumentException if the bytes are not a valid checkpoint
   */
  FlowCheckpoint deserializeCheckpoint(byte[] bytes);
}
