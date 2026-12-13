package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.event.DisableDefaultEventProfiles;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.PersistField;
import com.flower.persistence.anno.Persistent;
import com.flower.persistence.json.JsonStateSerializer;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

/** Startup validation of the persistence annotations, registered by FlowerPersistence.install. */
public class PersistenceValidatorTest {
  /** Installs persistence, registers {@code flowTypes}, and returns initialize()'s error message. */
  static String initializeFails(Class<?>... flowTypes) {
    Flower flower = new Flower();
    try {
      FlowerPersistence.install(flower, new InMemoryFlowStore());
      flower.registerFlowWithDependencies(flowTypes);
      IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);
      // The engine never becomes available
      assertThrows(IllegalStateException.class, () -> flower.getFlowExec(flowTypes[0]));
      return e.getMessage();
    } finally {
      flower.shutdownScheduler();
    }
  }

  static void assertFails(Class<?> flowType, String messagePart) {
    String message = initializeFails(flowType);
    assertTrue(message.contains(messagePart), message);
  }

  @Test
  void acceptsValidFlows() throws Exception {
    Flower flower = new Flower();
    try {
      FlowerPersistence.install(flower, new InMemoryFlowStore());
      // PV_ChildFlow brings its abstract @Persistent parent, which has no EventProfiles and no no-arg constructor
      flower.registerFlowWithDependencies(PV_ValidFlow.class, PV_ChildFlow.class, PV_TransientFlow.class);
      flower.initialize();

      PV_ValidFlow done = flower.getFlowExec(PV_ValidFlow.class).runFlow(new PV_ValidFlow()).getFuture().get();
      assertEquals("BTC", done.symbol);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void rejectsInvalidPersistentStateMappings() {
    assertFails(PV_UnknownListedFlow.class, "names no @State field");
  }

  @Test
  void rejectsStrayPersistOnAFlow() {
    assertFails(PV_StrayPersistFlow.class, "@Persist field [symbol] of [" + PV_StrayPersistFlow.class.getName());
  }

  @Test
  void rejectsStrayPersistInAJavaSuperclass() {
    assertFails(PV_StraySuperclassFlow.class, "@Persist field [cached] of [" + PV_PlainBase.class.getName());
  }

  @Test
  void rejectsStrayPersistOnAnAttachedEventProfile() {
    assertFails(PV_StrayProfileFlow.class, "@Persist field [count] of [" + PV_StrayProfile.class.getName());
  }

  @Test
  void rejectsInvalidAttachedPersistentEventProfiles() {
    assertFails(PV_InvalidProfileFlow.class, "names no @State field");
  }

  @Test
  void rejectsAPersistentFlowWithoutThePersistenceProfile() {
    assertFails(PV_NoPersistenceProfileFlow.class, "doesn't have PersistenceProfile attached");
  }

  @Test
  void rejectsAPersistentFlowWithoutANoArgConstructor() {
    assertFails(PV_NoNoArgConstructorFlow.class, "needs a no-arg constructor");
  }

  @Test
  void rejectsShadowedStateNamesOnPersistentFlows() {
    assertFails(PV_ShadowingChildFlow.class, "@State [value] of @Persistent Flow [" + PV_ShadowingChildFlow.class.getName());
  }

  @Test
  void reportsAllErrorsAtOnce_sorted() {
    String message = initializeFails(PV_StrayPersistFlow.class, PV_NoPersistenceProfileFlow.class);
    assertTrue(message.contains("@Persist field [symbol]"), message);
    assertTrue(message.contains("doesn't have PersistenceProfile attached"), message);
    List<String> lines = Arrays.asList(message.split("\n - "));
    List<String> problems = lines.subList(1, lines.size());
    assertEquals(problems.stream().sorted().collect(Collectors.toList()), problems);
  }

  @Test
  void anInvalidMappingDoesntHideTheOtherChecks() {
    String message = initializeFails(PV_ManyProblemsFlow.class);
    assertTrue(message.contains("names no @State field"), message);
    assertTrue(message.contains("needs a no-arg constructor"), message);
    assertTrue(message.contains("doesn't have PersistenceProfile attached"), message);
  }

  @Test
  void keepsTheExceptionsBehindTheErrors() {
    Flower flower = new Flower();
    try {
      FlowerPersistence.install(flower, new InMemoryFlowStore());
      flower.registerFlow(PV_FailingSerializerFlow.class);
      IllegalStateException e = assertThrows(IllegalStateException.class, flower::initialize);

      assertEquals(1, e.getSuppressed().length, e.toString());
      boolean found = false;
      for (Throwable t = e.getSuppressed()[0]; t != null; t = t.getCause()) {
        found |= "Invalid serializer configuration".equals(t.getMessage());
      }
      assertTrue(found, "original exception not in the suppressed exception's causes");
    } finally {
      flower.shutdownScheduler();
    }
  }
}

@FlowType(name = "PV_ManyProblems", firstStep = "first")
@DisableDefaultEventProfiles(all = true)
@Persistent(persist = {@PersistField(name = "missing")})
class PV_ManyProblemsFlow {
  PV_ManyProblemsFlow(String argument) {}

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

class PV_FailingSerializer extends JsonStateSerializer {
  PV_FailingSerializer() {
    throw new IllegalStateException("Invalid serializer configuration");
  }
}

@FlowType(name = "PV_FailingSerializer", firstStep = "first")
@Persistent(serializer = PV_FailingSerializer.class)
class PV_FailingSerializerFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_Valid", firstStep = "first")
@Persistent
class PV_ValidFlow {
  @State @Persist String symbol = "BTC";

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_AbstractParent", firstStep = "first")
@Persistent
abstract class PV_AbstractParentFlow {
  @State @Persist @Nullable String symbol;

  PV_AbstractParentFlow(@Nullable String symbol) {
    this.symbol = symbol;
  }

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_Child", extendz = PV_AbstractParentFlow.class)
class PV_ChildFlow extends PV_AbstractParentFlow {
  PV_ChildFlow() {
    super(null);
  }
}

/** Not @Persistent, no @Persist: not saved, nothing to check. */
@FlowType(name = "PV_Transient", firstStep = "first")
class PV_TransientFlow {
  @State @Nullable String symbol;

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_UnknownListed", firstStep = "first")
@Persistent(persist = {@PersistField(name = "missing")})
class PV_UnknownListedFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

/** A forgotten @Persistent. */
@FlowType(name = "PV_StrayPersist", firstStep = "first")
class PV_StrayPersistFlow {
  @State @Persist @Nullable String symbol;

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

class PV_PlainBase {
  @Persist @Nullable String cached;
}

@FlowType(name = "PV_StraySuperclass", firstStep = "first")
class PV_StraySuperclassFlow extends PV_PlainBase {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "PV_StrayProfile")
class PV_StrayProfile {
  @State @Persist int count;

  public PV_StrayProfile() {}
}

@FlowType(name = "PV_StrayProfileFlow", firstStep = "first")
@EventProfiles({PV_StrayProfile.class})
class PV_StrayProfileFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@EventProfileContainer(name = "PV_InvalidProfile")
@Persistent(persist = {@PersistField(name = "missing")})
class PV_InvalidProfile {
  public PV_InvalidProfile() {}
}

@FlowType(name = "PV_InvalidProfileFlow", firstStep = "first")
@EventProfiles({PV_InvalidProfile.class})
class PV_InvalidProfileFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_NoPersistenceProfile", firstStep = "first")
@DisableDefaultEventProfiles(all = true)
@Persistent
class PV_NoPersistenceProfileFlow {
  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_NoNoArgConstructor", firstStep = "first")
@Persistent
class PV_NoNoArgConstructorFlow {
  @State @Persist final String symbol;

  PV_NoNoArgConstructorFlow(String symbol) {
    this.symbol = symbol;
  }

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_ShadowingParent", firstStep = "first")
@Persistent
class PV_ShadowingParentFlow {
  @State(name = "value") @Persist @Nullable String parentValue;

  @SimpleStepFunction
  static Transition first(@Terminal Transition end) {
    return end;
  }
}

@FlowType(name = "PV_ShadowingChild", extendz = PV_ShadowingParentFlow.class)
class PV_ShadowingChildFlow extends PV_ShadowingParentFlow {
  @State(name = "value") @Persist @Nullable String childValue;
}
