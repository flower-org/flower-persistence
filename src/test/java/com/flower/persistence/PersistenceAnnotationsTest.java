package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.PersistField;
import com.flower.persistence.anno.Persistent;
import com.flower.persistence.json.JsonFieldSerializer;
import org.junit.jupiter.api.Test;

public class PersistenceAnnotationsTest {
  @Persistent
  static class BaseFlow {
    @Persist String symbol = "";
  }

  static class SubFlow extends BaseFlow {}

  @Persistent(version = 3)
  static class VersionedFlow {}

  abstract static class LibraryBaseFlow {
    String qty = "";
    String symbol = "";
  }

  @Persistent(
      persist = {
        @PersistField(name = "qty", serializer = TestFieldSerializer.class),
        @PersistField(name = "symbol")
      })
  static class ListedFieldsFlow extends LibraryBaseFlow {}

  static class TestFieldSerializer extends JsonFieldSerializer {}

  @Test
  void defaults() throws Exception {
    Persistent persistent = BaseFlow.class.getAnnotation(Persistent.class);
    Persist persist = BaseFlow.class.getDeclaredField("symbol").getAnnotation(Persist.class);

    assertEquals(1, persistent.version());
    // Not set: inherited, else JsonStateSerializer
    assertEquals(StateSerializer.class, persistent.serializer());
    assertEquals(JsonFieldSerializer.class, persist.serializer());
    assertEquals(3, VersionedFlow.class.getAnnotation(Persistent.class).version());
  }

  @Test
  void persistListsFieldsByName() {
    assertEquals(0, BaseFlow.class.getAnnotation(Persistent.class).persist().length);
    PersistField[] persist = ListedFieldsFlow.class.getAnnotation(Persistent.class).persist();
    assertEquals(2, persist.length);
    assertEquals("qty", persist[0].name());
    assertEquals(TestFieldSerializer.class, persist[0].serializer());
    assertEquals("symbol", persist[1].name());
    assertEquals(JsonFieldSerializer.class, persist[1].serializer());
  }

  @Test
  void persistentIsInherited() {
    assertNotNull(SubFlow.class.getAnnotation(Persistent.class));
  }
}
