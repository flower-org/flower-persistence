package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.event.EventProfiles;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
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

  @Test
  void delegatesToTheWrappedEngine() throws Exception {
    Flower flower = new Flower();
    PersistentFlower persistentFlower = new PersistentFlower(flower);
    try {
      persistentFlower.registerFlow(TestFlow.class);
      persistentFlower.registerEventProfile(Profile.class);
      persistentFlower.initialize();

      assertSame(flower, persistentFlower.engine());
      assertEquals(Set.of(Profile.class), persistentFlower.getEventProfiles(TestFlow.class));
      TestFlow result = persistentFlower.getFlowExec(TestFlow.class).runFlow(new TestFlow()).getFuture().get();
      assertEquals("done", result.result);
    } finally {
      persistentFlower.shutdownScheduler();
    }
  }
}
