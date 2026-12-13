package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import com.flower.anno.di.DisableDefaultDependencyInjection;
import com.flower.anno.di.Inject;
import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import java.util.EnumSet;
import java.util.Set;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

public class FlowerPersistenceTest {
  @FlowType(firstStep = "first")
  @EventProfiles({Profile.class})
  static class TestFlow {
    @State @Nullable String result;

    @SimpleStepFunction
    static Transition first(@Out OutPrm<String> result, @Terminal Transition end) {
      result.setOutValue("done");
      return end;
    }
  }

  @EventProfileContainer(name = "FlowerPersistenceTestProfile")
  static class Profile {
    public Profile() {}
  }

  /** An application's default DI profile, providing a dependency named like PersistenceProfile's. */
  @DependencyInjectionProfile
  interface AppDeps {
    @DependencyInjectionState
    String getFlowStore();
  }

  @FlowType(firstStep = "first")
  @Inject(PersistenceDependencies.class)
  @DisableDefaultDependencyInjection(AppDeps.class)
  static class StoreReadingFlow {
    @State(init = Init.INJECTED) FlowStore flowStore;
    @State @Nullable FlowStore seen;

    @SimpleStepFunction
    static Transition first(@In FlowStore flowStore, @Out OutPrm<FlowStore> seen, @Terminal Transition end) {
      seen.setOutValue(flowStore);
      return end;
    }
  }

  @Test
  void persistenceDependencies_areInjectedOnlyWhereAttached() throws Exception {
    InMemoryFlowStore store = new InMemoryFlowStore();
    Flower flower = new Flower();
    try {
      FlowerPersistence persistence = FlowerPersistence.install(flower, store);
      // PersistenceProfile disables default DI profiles, so this one's "flowStore" doesn't collide with its own
      flower.registerDependencyInjectionProfile(AppDeps.class, () -> "not a store", true);
      flower.registerFlow(TestFlow.class, StoreReadingFlow.class);
      flower.registerEventProfile(Profile.class);
      flower.initialize();

      assertSame(store, persistence.dependencies().getFlowStore());
      StoreReadingFlow result =
          flower.getFlowExec(StoreReadingFlow.class).runFlow(new StoreReadingFlow()).getFuture().get();
      assertSame(store, result.seen);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void installsTheDefaultPersistenceProfileOnTheEngine() throws Exception {
    Flower flower = new Flower();
    try {
      FlowerPersistence persistence = FlowerPersistence.install(flower, new InMemoryFlowStore());
      flower.registerFlow(TestFlow.class);
      flower.registerEventProfile(Profile.class);
      flower.initialize();

      assertSame(flower, persistence.engine());
      assertEquals(FlowerPersistence.DEFAULT_CHECKPOINTS, persistence.dependencies().getCheckpoints());
      assertEquals(Set.of(Profile.class, PersistenceProfile.class), flower.getEventProfiles(TestFlow.class));
      TestFlow result = flower.getFlowExec(TestFlow.class).runFlow(new TestFlow()).getFuture().get();
      assertEquals("done", result.result);
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void savesAtTheGivenCheckpoints() {
    Flower flower = new Flower();
    try {
      FlowerPersistence persistence =
          FlowerPersistence.install(flower, new InMemoryFlowStore(), EnumSet.of(Checkpoint.AFTER_FLOW));
      assertEquals(Set.of(Checkpoint.AFTER_FLOW), persistence.dependencies().getCheckpoints());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void rejectsAnInitializedEngine() {
    Flower flower = new Flower();
    try {
      flower.registerFlow(TestFlow.class);
      flower.registerEventProfile(Profile.class);
      flower.initialize();
      IllegalStateException e =
          assertThrows(
              IllegalStateException.class, () -> FlowerPersistence.install(flower, new InMemoryFlowStore()));
      assertTrue(e.getMessage().contains("before initialize()"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }

  @Test
  void rejectsASecondInstall_leavingTheFirstOneInPlace() throws Exception {
    InMemoryFlowStore store = new InMemoryFlowStore();
    Flower flower = new Flower();
    try {
      FlowerPersistence persistence = FlowerPersistence.install(flower, store);
      assertThrows(IllegalStateException.class, () -> FlowerPersistence.install(flower, new InMemoryFlowStore()));
      flower.registerFlow(StoreReadingFlow.class);
      flower.initialize();

      StoreReadingFlow result =
          flower.getFlowExec(StoreReadingFlow.class).runFlow(new StoreReadingFlow()).getFuture().get();
      assertSame(store, result.seen);
      assertSame(store, persistence.dependencies().getFlowStore());
    } finally {
      flower.shutdownScheduler();
    }
  }
}
