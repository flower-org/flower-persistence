package com.flower.persistence;

import java.util.Objects;

/** Identifies the type and version of a persisted state object. */
public final class StateRecordHeader {
  private final String typeName;
  private final int version;

  /**
   * @param typeName {@code @FlowType} / {@code @EventProfileContainer} name of the state object's type
   * @param version {@code @Persistent(version)} of the type, at least 1
   */
  public StateRecordHeader(String typeName, int version) {
    if (version < 1) {
      throw new IllegalArgumentException("Version must be at least 1: " + version);
    }
    this.typeName = Objects.requireNonNull(typeName);
    this.version = version;
  }

  public String typeName() {
    return typeName;
  }

  public int version() {
    return version;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof StateRecordHeader)) return false;
    StateRecordHeader that = (StateRecordHeader) o;
    return version == that.version && typeName.equals(that.typeName);
  }

  @Override
  public int hashCode() {
    return Objects.hash(typeName, version);
  }

  @Override
  public String toString() {
    return typeName + " v" + version;
  }
}
