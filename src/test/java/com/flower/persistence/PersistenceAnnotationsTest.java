package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.Persistent;
import com.flower.persistence.json.JsonFieldSerializer;
import com.flower.persistence.json.JsonStateSerializer;
import org.junit.jupiter.api.Test;

public class PersistenceAnnotationsTest {
  @Persistent
  static class BaseFlow {
    @Persist String symbol = "";
  }

  static class SubFlow extends BaseFlow {}

  @Persistent(version = 3)
  static class VersionedFlow {}

  @Test
  void defaults() throws Exception {
    Persistent persistent = BaseFlow.class.getAnnotation(Persistent.class);
    Persist persist = BaseFlow.class.getDeclaredField("symbol").getAnnotation(Persist.class);

    assertEquals(1, persistent.version());
    assertEquals(JsonStateSerializer.class, persistent.serializer());
    assertEquals(JsonFieldSerializer.class, persist.serializer());
    assertEquals(3, VersionedFlow.class.getAnnotation(Persistent.class).version());
  }

  @Test
  void persistentIsInherited() {
    assertNotNull(SubFlow.class.getAnnotation(Persistent.class));
  }
}
