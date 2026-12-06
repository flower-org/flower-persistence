package com.flower.persistence;

import java.lang.reflect.Type;

/**
 * Serializes the value of a single state field to bytes and back.
 *
 * <p>Bytes keep the format open: JSON, protobuf, compression, encryption etc. Implementations must be
 * stateless (instances are shared) and have a no-arg constructor, to be usable in {@code @Persist}.
 */
public interface FieldSerializer {
  /**
   * Serializes a field value.
   *
   * @param value field value, never null: null values are recorded in the {@link StateRecord}
   * @return serialized value
   */
  byte[] serialize(Object value);

  /**
   * Deserializes a field value.
   *
   * @param bytes value serialized by {@link #serialize}
   * @param fieldType generic type of the field, e.g. {@code List<String>}
   * @return field value, never null
   */
  Object deserialize(byte[] bytes, Type fieldType);
}
