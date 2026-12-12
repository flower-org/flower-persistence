package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.anno.di.DependencyInjectionProfile;
import com.flower.anno.di.DependencyInjectionState;
import com.flower.anno.di.Inject;
import com.flower.anno.event.EventType;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.anno.functions.SimpleStepFunction;
import com.flower.anno.params.common.In;
import com.flower.anno.params.common.Out;
import com.flower.anno.params.transit.StepRef;
import com.flower.anno.params.transit.Terminal;
import com.flower.conf.FlowResume;
import com.flower.conf.OutPrm;
import com.flower.conf.Transition;
import com.flower.engine.Flower;
import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.Persistent;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

/** A Flow with Dependency Injection saved by PersistentFlower, restored, and resumed on a "restarted" engine. */
public class PersistenceDependencyInjectionTest {
  static PersistentFlower engine(PersistenceProfileTest.RecordingStore store, String clientName) {
    PersistentFlower flower = new PersistentFlower(new Flower(), store);
    flower.registerDependencyInjectionProfile(PDI_Deps.class, () -> new PDI_Client(clientName));
    flower.registerFlow(PDI_OrderFlow.class);
    flower.initialize();
    return flower;
  }

  @Test
  void injectedFieldsAreNotSaved_andAreInjectedAgainOnResume() throws Exception {
    PersistenceProfileTest.RecordingStore store = new PersistenceProfileTest.RecordingStore(0);
    PersistentFlower first = engine(store, "live");
    FlowCheckpoint afterFirstStep;
    try {
      PDI_OrderFlow flow = new PDI_OrderFlow();
      flow.symbol = "ETH";
      PDI_OrderFlow done =
          first.getFlowExec(PDI_OrderFlow.class).runFlow(flow).getFuture().get(10, TimeUnit.SECONDS);
      assertEquals("live", done.secondSeen);

      for (FlowCheckpoint checkpoint : store.saved) {
        assertFalse(checkpoint.flowState().hasField("client"), checkpoint.toString());
        assertTrue(checkpoint.flowState().hasField("symbol"), checkpoint.toString());
      }
      afterFirstStep =
          store.saved.stream()
              .filter(c -> c.at() == Checkpoint.AFTER_STEP_ITERATION && "first".equals(c.step()))
              .findFirst()
              .orElseThrow();
    } finally {
      first.shutdownScheduler();
    }

    PDI_OrderFlow restored = new PDI_OrderFlow();
    PersistentStateMapping.of(PDI_OrderFlow.class).restore(restored, afterFirstStep.flowState());
    assertEquals("ETH", restored.symbol);
    assertEquals("live", restored.firstSeen);
    assertNull(restored.client);

    PersistentFlower restarted = engine(new PersistenceProfileTest.RecordingStore(0), "restarted");
    try {
      PDI_OrderFlow resumed =
          restarted
              .getFlowResumer(PDI_OrderFlow.class)
              .resume(
                  FlowResume.after(EventType.AFTER_STEP_ITERATION, restored)
                      .step(afterFirstStep.step())
                      .nextStep(afterFirstStep.nextStep())
                      .build())
              .getFuture()
              .get(10, TimeUnit.SECONDS);
      assertEquals("live", resumed.firstSeen);
      assertEquals("restarted", resumed.secondSeen);
      assertEquals("restarted", resumed.client.name);
    } finally {
      restarted.shutdownScheduler();
    }
  }
}

class PDI_Client {
  final String name;

  PDI_Client(String name) {
    this.name = name;
  }
}

@DependencyInjectionProfile
interface PDI_Deps {
  @DependencyInjectionState
  PDI_Client getClient();
}

@FlowType(name = "PDI_Order", firstStep = "first")
@Inject(PDI_Deps.class)
@Persistent
class PDI_OrderFlow {
  @State(init = Init.INJECTED) PDI_Client client;
  @State @Persist String symbol = "BTC";
  @State @Persist @Nullable String firstSeen;
  @State @Persist @Nullable String secondSeen;

  @SimpleStepFunction
  static Transition first(@In PDI_Client client, @Out OutPrm<String> firstSeen, @StepRef Transition second) {
    firstSeen.setOutValue(client.name);
    return second;
  }

  @SimpleStepFunction
  static Transition second(@In PDI_Client client, @Out OutPrm<String> secondSeen, @Terminal Transition end) {
    secondSeen.setOutValue(client.name);
    return end;
  }
}
