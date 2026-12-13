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
import com.flower.conf.UnattachedEventProfileStates;
import com.flower.engine.Flower;
import java.util.Set;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

public class PersistentFlowerTest {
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

  @EventProfileContainer(name = "PersistentFlowerTestProfile")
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
    PersistentFlower persistentFlower = new PersistentFlower(new Flower(), store);
    try {
      // PersistenceProfile disables default DI profiles, so this one's "flowStore" doesn't collide with its own
      persistentFlower.registerDependencyInjectionProfile(AppDeps.class, () -> "not a store", true);
      persistentFlower.registerFlow(TestFlow.class, StoreReadingFlow.class);
      persistentFlower.registerEventProfile(Profile.class);
      persistentFlower.initialize();

      assertSame(store, persistentFlower.dependencies().getFlowStore());
      StoreReadingFlow result =
          persistentFlower.getFlowExec(StoreReadingFlow.class).runFlow(new StoreReadingFlow()).getFuture().get();
      assertSame(store, result.seen);
    } finally {
      persistentFlower.shutdownScheduler();
    }
  }

  @Test
  void delegatesToTheWrappedEngine() throws Exception {
    Flower flower = new Flower();
    PersistentFlower persistentFlower = new PersistentFlower(flower, new InMemoryFlowStore());
    try {
      persistentFlower.registerFlow(TestFlow.class);
      persistentFlower.registerEventProfile(Profile.class);
      persistentFlower.initialize();

      assertSame(flower, persistentFlower.engine());
      assertEquals(Set.of(Profile.class, PersistenceProfile.class), persistentFlower.getEventProfiles(TestFlow.class));
      TestFlow result = persistentFlower.getFlowExec(TestFlow.class).runFlow(new TestFlow()).getFuture().get();
      assertEquals("done", result.result);
    } finally {
      persistentFlower.shutdownScheduler();
    }
  }

  @Test
  void configurationValidatorsKeepTheWrappedEngineUnavailable() {
    Flower flower = new Flower();
    PersistentFlower persistentFlower = new PersistentFlower(flower, new InMemoryFlowStore());
    try {
      persistentFlower.registerFlow(TestFlow.class);
      persistentFlower.registerEventProfile(Profile.class);
      persistentFlower.registerConfigurationValidator(
          configuration -> {
            assertEquals(Set.of(Profile.class, PersistenceProfile.class), configuration.getEventProfiles(TestFlow.class));
            throw new IllegalStateException("rejected");
          });

      assertThrows(IllegalStateException.class, persistentFlower::initialize);
      // A caller holding the wrapped engine can't run Flows either
      assertThrows(IllegalStateException.class, () -> flower.getFlowExec(TestFlow.class));
      assertThrows(IllegalStateException.class, () -> persistentFlower.getFlowExec(TestFlow.class));
    } finally {
      persistentFlower.shutdownScheduler();
    }
  }

  @Test
  void delegatesUnattachedEventProfileStatesToTheWrappedEngine() {
    Flower flower = new Flower();
    PersistentFlower persistentFlower = new PersistentFlower(flower, new InMemoryFlowStore());
    try {
      assertEquals(UnattachedEventProfileStates.FAIL, persistentFlower.getUnattachedEventProfileStates());
      persistentFlower.setUnattachedEventProfileStates(UnattachedEventProfileStates.WARN);
      assertEquals(UnattachedEventProfileStates.WARN, flower.getUnattachedEventProfileStates());
      flower.setUnattachedEventProfileStates(UnattachedEventProfileStates.FAIL);
      assertEquals(UnattachedEventProfileStates.FAIL, persistentFlower.getUnattachedEventProfileStates());
    } finally {
      persistentFlower.shutdownScheduler();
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
          assertThrows(IllegalStateException.class, () -> new PersistentFlower(flower, new InMemoryFlowStore()));
      assertTrue(e.getMessage().contains("before initialize()"), e.getMessage());
    } finally {
      flower.shutdownScheduler();
    }
  }
}
