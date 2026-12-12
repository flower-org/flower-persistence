package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.PersistField;
import com.flower.persistence.anno.Persistent;
import com.flower.persistence.json.JsonStateSerializer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

public class PersistentStateMappingTest {
  @Test
  void notPersistentTypesAreNotSaved() {
    assertNull(PersistentStateMapping.of(PT_PlainFlow.class));
    assertNull(PersistentStateMapping.of(PT_PlainProfile.class));
  }

  @Test
  void namesFollowFlowersRules() {
    assertEquals("PT_Named", PersistentStateMapping.of(PT_NamedFlow.class).header().typeName());
    assertEquals(PT_UnnamedFlow.class.getCanonicalName(), PersistentStateMapping.of(PT_UnnamedFlow.class).header().typeName());
    assertEquals("PT_Profile", PersistentStateMapping.of(PT_Profile.class).header().typeName());
  }

  @Test
  void savesPersistFieldsByStateName() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_NamedFlow.class);
    assertEquals(List.of("symbol", "qty"), type.fieldNames());
    assertEquals(1, type.header().version());
    assertTrue(type.serializer() instanceof JsonStateSerializer);

    PT_NamedFlow flow = new PT_NamedFlow();
    flow.symbol = "BTC";
    flow.quantity = 3;
    flow.cache = "not saved";
    StateRecord record = type.capture(flow);
    assertEquals("\"BTC\"", text(record.field("symbol")));
    assertEquals("3", text(record.field("qty")));
    assertTrue(!record.hasField("cache"));

    PT_NamedFlow restored = new PT_NamedFlow();
    type.restore(restored, record);
    assertEquals("BTC", restored.symbol);
    assertEquals(3, restored.quantity);
    assertNull(restored.cache);
  }

  @Test
  void nullFieldsAreRecordedAsNull() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_NamedFlow.class);
    PT_NamedFlow flow = new PT_NamedFlow();
    StateRecord record = type.capture(flow);
    assertTrue(record.hasField("symbol"));
    assertNull(record.field("symbol"));

    PT_NamedFlow restored = new PT_NamedFlow();
    restored.symbol = "x";
    type.restore(restored, record);
    assertNull(restored.symbol);
  }

  @Test
  void restoreRejectsOtherTypesAndNewerVersions() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_NamedFlow.class);
    assertThrows(
        IllegalArgumentException.class,
        () -> type.restore(new PT_NamedFlow(), new StateRecord(new StateRecordHeader("Other", 1), Map.of())));
    assertThrows(
        IllegalArgumentException.class,
        () -> type.restore(new PT_NamedFlow(), new StateRecord(new StateRecordHeader("PT_Named", 2), Map.of())));
  }

  @Test
  void listedFieldsOfANonPersistentBaseAreSaved() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_ListingChildFlow.class);
    assertEquals(List.of("own", "base"), type.fieldNames());
  }

  @Test
  void subclassKeepsParentsListAndSerializerAndBumpsVersion() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_VersionedChildFlow.class);
    assertEquals(2, type.header().version());
    assertSame(PT_CustomStateSerializer.class, type.serializer().getClass());
    assertEquals(List.of("extra", "base"), type.fieldNames());
  }

  /** The codec follows Flower: the child's field wins. The startup validator will reject this on @Persistent Flows. */
  @Test
  void childStateNamesShadowTheParents() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_ShadowingChildFlow.class);
    PT_ShadowingChildFlow flow = new PT_ShadowingChildFlow();
    flow.childValue = "child";
    assertEquals("\"child\"", text(type.capture(flow).field("value")));
  }

  @Test
  void eventProfilesSaveOnlyTheirDeclaredFields() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_Profile.class);
    assertEquals(List.of("steps"), type.fieldNames());
  }

  @Test
  void invalidListsAreRejected() {
    assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_UnknownListedFlow.class));
    assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_DuplicateListedFlow.class));
    assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_StaticPersistFlow.class));
    assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_NotAFlowOrProfile.class));
  }

  @Test
  void genericFieldsOfABaseFlowAreResolvedAgainstTheConcreteFlow() {
    PersistentStateMapping mapping = PersistentStateMapping.of(PT_InstantFlow.class);
    Instant now = Instant.parse("2026-12-01T10:15:30Z");
    PT_InstantFlow flow = new PT_InstantFlow();
    flow.value = now;
    flow.values = List.of(now);

    PT_InstantFlow restored = new PT_InstantFlow();
    mapping.restore(restored, mapping.capture(flow));
    // Unresolved, T would be read back as a String
    assertEquals(now, restored.value);
    assertEquals(List.of(now), restored.values);
  }

  @Test
  void persistentOnlyThroughJavaInheritanceIsRejected() {
    IllegalStateException forgottenExtendz =
        assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_NoExtendzChildFlow.class));
    assertTrue(forgottenExtendz.getMessage().contains("@FlowType(extendz"), forgottenExtendz.getMessage());
    IllegalStateException profile =
        assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_ChildProfile.class));
    assertTrue(profile.getMessage().contains("an EventProfile inherits no @State"), profile.getMessage());
  }

  @Test
  void annotationsOutsideFlowersChainAreRejectedEvenIfTheChildIsPersistent() {
    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_OwnPersistentNoExtendzFlow.class));
    assertTrue(e.getMessage().contains(PT_PersistentParentFlow.class.getName()), e.getMessage());
  }

  @Test
  void versionMustBeAtLeastOne() {
    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_VersionZeroFlow.class));
    assertTrue(e.getMessage().contains("must be at least 1"), e.getMessage());
  }

  @Test
  void persistWithoutStateIsRejected() {
    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_PersistWithoutStateFlow.class));
    assertTrue(e.getMessage().contains("isn't a @State field"), e.getMessage());
  }

  @Test
  void injectedFieldsAreRejected() {
    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_PersistInjectedFlow.class));
    assertTrue(e.getMessage().contains("is @State(init = INJECTED)"), e.getMessage());
    e = assertThrows(IllegalStateException.class, () -> PersistentStateMapping.of(PT_ListedInjectedFlow.class));
    assertTrue(e.getMessage().contains("is @State(init = INJECTED)"), e.getMessage());
  }

  @Test
  void finalFieldsAreRestored() {
    PersistentStateMapping mapping = PersistentStateMapping.of(PT_FinalFieldFlow.class);
    StateRecord record = mapping.capture(new PT_FinalFieldFlow("ETH", List.of("a", "b")));

    PT_FinalFieldFlow restored = new PT_FinalFieldFlow("unset", List.of());
    mapping.restore(restored, record);
    // Read through a method, not the field directly: shows the object's field changed
    assertEquals("ETH", restored.symbol());
    assertEquals(List.of("a", "b"), restored.items());
  }

  @Test
  void customFieldSerializersAreUsed() {
    PersistentStateMapping type = PersistentStateMapping.of(PT_CustomFieldFlow.class);
    PT_CustomFieldFlow flow = new PT_CustomFieldFlow();
    flow.secret = "abc";
    byte[] bytes = type.capture(flow).field("secret");
    assertArrayEquals("cba".getBytes(StandardCharsets.UTF_8), bytes);

    PT_CustomFieldFlow restored = new PT_CustomFieldFlow();
    type.restore(restored, type.capture(flow));
    assertEquals("abc", restored.secret);
  }

  static String text(@Nullable byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  /** Reverses a String's characters: shows a custom FieldSerializer is used. */
  static final class ReversingSerializer implements FieldSerializer {
    @Override
    public byte[] serialize(Object value) {
      return new StringBuilder((String) value).reverse().toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public Object deserialize(byte[] bytes, java.lang.reflect.Type fieldType) {
      return new StringBuilder(new String(bytes, StandardCharsets.UTF_8)).reverse().toString();
    }
  }
}

@FlowType(firstStep = "first")
class PT_PlainFlow {}

@EventProfileContainer(name = "PT_Plain")
class PT_PlainProfile {}

@FlowType(name = "PT_Named", firstStep = "first")
@Persistent
class PT_NamedFlow {
  @State @Persist @Nullable String symbol;
  @State(name = "qty") @Persist int quantity;
  @State @Nullable String cache;
}

@FlowType(firstStep = "first")
@Persistent
class PT_UnnamedFlow {}

@EventProfileContainer(name = "PT_Profile")
@Persistent
class PT_Profile {
  @State @Persist int steps;
  @State @Nullable String notSaved;
}

@FlowType(firstStep = "first")
abstract class PT_BaseFlow {
  @State @Nullable String base;
}

@FlowType(extendz = PT_BaseFlow.class)
@Persistent(persist = {@PersistField(name = "base")})
class PT_ListingChildFlow extends PT_BaseFlow {
  @State @Persist @Nullable String own;
}

class PT_CustomStateSerializer extends JsonStateSerializer {}

@FlowType(extendz = PT_BaseFlow.class)
@Persistent(serializer = PT_CustomStateSerializer.class, persist = {@PersistField(name = "base")})
class PT_ListingParentFlow extends PT_BaseFlow {}

@FlowType(extendz = PT_ListingParentFlow.class)
@Persistent(version = 2)
class PT_VersionedChildFlow extends PT_ListingParentFlow {
  @State @Persist @Nullable String extra;
}

@FlowType(firstStep = "first")
@Persistent
class PT_ShadowingParentFlow {
  @State(name = "value") @Persist @Nullable String parentValue;
}

@FlowType(extendz = PT_ShadowingParentFlow.class)
class PT_ShadowingChildFlow extends PT_ShadowingParentFlow {
  @State(name = "value") @Persist @Nullable String childValue;
}

@FlowType(firstStep = "first")
@Persistent(persist = {@PersistField(name = "missing")})
class PT_UnknownListedFlow {}

@FlowType(firstStep = "first")
@Persistent(persist = {@PersistField(name = "twice")})
class PT_DuplicateListedFlow {
  @State @Persist @Nullable String twice;
}

@FlowType(firstStep = "first")
@Persistent
class PT_StaticPersistFlow {
  @State @Persist @Nullable static String shared;
}

@Persistent
class PT_NotAFlowOrProfile {}

@FlowType(firstStep = "first")
@Persistent
class PT_PersistInjectedFlow {
  @State(init = Init.INJECTED) @Persist Object client;
}

@FlowType(firstStep = "first")
@Persistent(persist = @PersistField(name = "client"))
class PT_ListedInjectedFlow {
  @State(init = Init.INJECTED) Object client;
}

@FlowType(firstStep = "first")
@Persistent
class PT_CustomFieldFlow {
  @State @Persist(serializer = PersistentStateMappingTest.ReversingSerializer.class) @Nullable String secret;
}

@FlowType(firstStep = "first")
@Persistent
abstract class PT_GenericBaseFlow<T> {
  @State @Persist @Nullable T value;
  @State @Persist @Nullable List<T> values;
}

@FlowType(extendz = PT_GenericBaseFlow.class)
class PT_InstantFlow extends PT_GenericBaseFlow<Instant> {}

@FlowType(firstStep = "first")
@Persistent
class PT_PersistentParentFlow {
  @State @Persist @Nullable String parent;
}

/** Forgot @FlowType(extendz = PT_PersistentParentFlow.class): Java inherits @Persistent, Flower no @State. */
@FlowType(firstStep = "first")
class PT_NoExtendzChildFlow extends PT_PersistentParentFlow {}

@EventProfileContainer(name = "PT_ChildProfile")
class PT_ChildProfile extends PT_Profile {}

@FlowType(firstStep = "first")
@Persistent
class PT_PersistWithoutStateFlow {
  @Persist @Nullable String notState;
}

/** Final fields set in the constructor (not compile-time constants, which javac would inline). */
@FlowType(firstStep = "first")
@Persistent
class PT_FinalFieldFlow {
  @State @Persist final String symbol;
  @State @Persist final List<String> items;

  PT_FinalFieldFlow(String symbol, List<String> items) {
    this.symbol = symbol;
    this.items = items;
  }

  String symbol() {
    return symbol;
  }

  List<String> items() {
    return items;
  }
}

/** Declares its own @Persistent, but forgot @FlowType(extendz): the parent's @Persist fields would be lost. */
@FlowType(firstStep = "first")
@Persistent(version = 2)
class PT_OwnPersistentNoExtendzFlow extends PT_PersistentParentFlow {}

@FlowType(firstStep = "first")
@Persistent(version = 0)
class PT_VersionZeroFlow {}
