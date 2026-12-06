package com.flower.persistence;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * Header and serialized fields of one state object.
 *
 * <p>Fields are keyed by {@code @State} name. A key mapped to {@code null} means the field was null; a
 * missing key means the record doesn't have the field at all (e.g. it was added in a later version), so
 * the field keeps the value set by the type's no-arg constructor.
 */
public final class StateRecord {
  private final StateRecordHeader header;
  private final Map<String, byte[]> fields;

  /**
   * @param header record header
   * @param fields serialized fields by {@code @State} name; values may be null. The map is copied, the
   *     byte arrays are not.
   */
  public StateRecord(StateRecordHeader header, Map<String, byte[]> fields) {
    this.header = Objects.requireNonNull(header);
    this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
  }

  public StateRecordHeader header() {
    return header;
  }

  /** Serialized fields by {@code @State} name, unmodifiable; values may be null. */
  public Map<String, byte[]> fields() {
    return fields;
  }

  public boolean hasField(String name) {
    return fields.containsKey(name);
  }

  /** Serialized value, or null if the field was null or is missing, see {@link #hasField}. */
  @Nullable
  public byte[] field(String name) {
    return fields.get(name);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof StateRecord)) return false;
    StateRecord that = (StateRecord) o;
    if (!header.equals(that.header) || !fields.keySet().equals(that.fields.keySet())) return false;
    for (Map.Entry<String, byte[]> entry : fields.entrySet()) {
      if (!Arrays.equals(entry.getValue(), that.fields.get(entry.getKey()))) return false;
    }
    return true;
  }

  @Override
  public int hashCode() {
    int hash = header.hashCode();
    for (Map.Entry<String, byte[]> entry : fields.entrySet()) {
      hash += entry.getKey().hashCode() ^ Arrays.hashCode(entry.getValue());
    }
    return hash;
  }

  @Override
  public String toString() {
    return "StateRecord{" + header + ", fields=" + fields.keySet() + "}";
  }
}
