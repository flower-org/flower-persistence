package com.flower.persistence;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flower.persistence.json.JsonFieldSerializer;
import com.flower.persistence.json.JsonStateSerializer;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

public class JsonSerializersTest {
  public static class Order {
    public String symbol = "";
    public BigDecimal qty = BigDecimal.ZERO;

    public Order() {}

    Order(String symbol, BigDecimal qty) {
      this.symbol = symbol;
      this.qty = qty;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof Order && ((Order) o).symbol.equals(symbol) && ((Order) o).qty.equals(qty);
    }

    @Override
    public int hashCode() {
      return symbol.hashCode();
    }
  }

  @SuppressWarnings("unused")
  static class Fields {
    List<Order> orders;
    int count;
    Instant time;
  }

  static Type fieldType(String name) throws NoSuchFieldException {
    return Fields.class.getDeclaredField(name).getGenericType();
  }

  final JsonFieldSerializer serializer = new JsonFieldSerializer();
  final JsonStateSerializer stateSerializer = new JsonStateSerializer();

  @Test
  void fieldSerializerRoundTripsGenericTypes() throws Exception {
    List<Order> orders = List.of(new Order("BTC-USDT", new BigDecimal("0.10")), new Order("ETH-USDT", BigDecimal.ONE));
    Type type = fieldType("orders");

    assertEquals(orders, serializer.deserialize(serializer.serialize(orders), type));
  }

  @Test
  void fieldSerializerRoundTripsPrimitivesAndJavaTime() throws Exception {
    Instant time = Instant.parse("2026-12-01T10:15:30.123Z");
    byte[] timeBytes = serializer.serialize(time);

    assertEquals("\"2026-12-01T10:15:30.123Z\"", new String(timeBytes, StandardCharsets.UTF_8));
    assertEquals(time, serializer.deserialize(timeBytes, fieldType("time")));
    assertEquals(42, serializer.deserialize(serializer.serialize(42), fieldType("count")));
  }

  @Test
  void fieldSerializerRejectsNullAndInvalidJson() throws Exception {
    byte[] nullJson = "null".getBytes(StandardCharsets.UTF_8);
    byte[] invalid = "{".getBytes(StandardCharsets.UTF_8);

    assertThrows(IllegalArgumentException.class, () -> serializer.deserialize(nullJson, fieldType("orders")));
    assertThrows(IllegalArgumentException.class, () -> serializer.deserialize(invalid, fieldType("orders")));
  }

  @Test
  void stateEmbedsJsonFieldsAndRoundTrips() throws Exception {
    Map<String, byte[]> fields = new LinkedHashMap<>();
    fields.put("symbol", serializer.serialize("BTC-USDT"));
    fields.put("count", serializer.serialize(3));
    StateRecord record = new StateRecord(new StateRecordHeader("OrderFlow", 2), fields);

    byte[] encoded = stateSerializer.serializeState(record);

    assertEquals(
        "{\"type\":\"OrderFlow\",\"version\":2,\"fields\":{"
            + "\"symbol\":{\"json\":\"BTC-USDT\"},\"count\":{\"json\":3}}}",
        new String(encoded, StandardCharsets.UTF_8));
    assertEquals(record, stateSerializer.deserializeState(encoded));
  }

  @Test
  void stateStoresNonJsonAndInexactJsonAsBase64() {
    byte[] binary = {0, 1, 2, (byte) 0xFF};
    byte[] spacedJson = "{ \"a\" : 1 }".getBytes(StandardCharsets.UTF_8);
    byte[] empty = new byte[0];
    Map<String, byte[]> fields = new LinkedHashMap<>();
    fields.put("binary", binary);
    fields.put("spacedJson", spacedJson);
    fields.put("empty", empty);
    StateRecord record = new StateRecord(new StateRecordHeader("OrderFlow", 1), fields);

    byte[] encoded = stateSerializer.serializeState(record);
    StateRecord decoded = stateSerializer.deserializeState(encoded);

    assertTrue(new String(encoded, StandardCharsets.UTF_8).contains("\"binary\":{\"base64\":\"AAEC/w==\"}"));
    assertArrayEquals(binary, decoded.field("binary"));
    assertArrayEquals(spacedJson, decoded.field("spacedJson"));
    assertArrayEquals(empty, decoded.field("empty"));
  }

  @Test
  void stateKeepsNullFieldsApartFromMissingOnes() {
    Map<String, byte[]> fields = new LinkedHashMap<>();
    fields.put("cache", null);
    StateRecord decoded = stateSerializer.deserializeState(stateSerializer.serializeState(new StateRecord(new StateRecordHeader("OrderFlow", 1), fields)));

    assertTrue(decoded.hasField("cache"));
    assertNull(decoded.field("cache"));
    assertFalse(decoded.hasField("missing"));
  }

  @Test
  void stateRejectsInvalidRecords() {
    for (String invalid : List.of(
        "not json",
        "[]",
        "{\"version\":1,\"fields\":{}}",
        "{\"type\":\"T\",\"fields\":{}}",
        "{\"type\":\"T\",\"version\":1}",
        "{\"type\":\"T\",\"version\":0,\"fields\":{}}",
        "{\"type\":\"T\",\"version\":1,\"fields\":{\"f\":1}}",
        "{\"type\":\"T\",\"version\":1,\"fields\":{\"f\":{\"base64\":\"!\"}}}")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> stateSerializer.deserializeState(invalid.getBytes(StandardCharsets.UTF_8)),
          invalid);
    }
  }

  @Test
  void checkpointRoundTripsWithEventProfileStatesEmbedded() {
    Map<String, byte[]> flowFields = new LinkedHashMap<>();
    flowFields.put("symbol", serializer.serialize("BTC-USDT"));
    StateRecord flowState = new StateRecord(new StateRecordHeader("OrderFlow", 1), flowFields);
    Map<String, byte[]> metricsFields = new LinkedHashMap<>();
    metricsFields.put("steps", serializer.serialize(5));
    byte[] metricsState = stateSerializer.serializeState(new StateRecord(new StateRecordHeader("Metrics", 1), metricsFields));
    byte[] encryptedState = {9, 8, 7};
    Map<String, byte[]> profileStates = new LinkedHashMap<>();
    profileStates.put("Metrics", metricsState);
    profileStates.put("Audit", encryptedState);
    FlowCheckpoint checkpoint = FlowCheckpoint.withTransition(
        Checkpoint.AFTER_STEP_ITERATION, "flow-1", "PLACE_ORDER", "WAIT_FILL", Instant.parse("2026-12-01T10:15:30Z"),
        flowState, profileStates);

    byte[] bytes = stateSerializer.serializeCheckpoint(checkpoint);

    assertEquals(
        "{\"flowId\":\"flow-1\",\"at\":\"AFTER_STEP_ITERATION\",\"step\":\"PLACE_ORDER\","
            + "\"nextStep\":\"WAIT_FILL\",\"executeAt\":\"2026-12-01T10:15:30Z\","
            + "\"flowState\":{\"type\":\"OrderFlow\",\"version\":1,\"fields\":{\"symbol\":{\"json\":\"BTC-USDT\"}}},"
            + "\"eventProfileStates\":{"
            + "\"Metrics\":{\"json\":{\"type\":\"Metrics\",\"version\":1,\"fields\":{\"steps\":{\"json\":5}}}},"
            + "\"Audit\":{\"base64\":\"CQgH\"}}}",
        new String(bytes, StandardCharsets.UTF_8));
    FlowCheckpoint decoded = stateSerializer.deserializeCheckpoint(bytes);
    assertEquals(checkpoint, decoded);
    assertArrayEquals(metricsState, decoded.eventProfileStates().get("Metrics"));
  }

  @Test
  void checkpointRoundTripsEveryCheckpoint() {
    StateRecord flowState = new StateRecord(new StateRecordHeader("OrderFlow", 1), Map.of());
    Instant executeAt = Instant.parse("2026-12-01T10:15:30Z");
    List<FlowCheckpoint> checkpoints = new ArrayList<>();
    checkpoints.add(FlowCheckpoint.beforeFlow("flow-1", flowState, Map.of()));
    for (Checkpoint at : List.of(Checkpoint.BEFORE_STEP, Checkpoint.BEFORE_STEP_ITERATION)) {
      checkpoints.add(FlowCheckpoint.atStep(at, "flow-1", "PLACE_ORDER", flowState, Map.of()));
    }
    for (Checkpoint at : List.of(Checkpoint.AFTER_TRANSIT, Checkpoint.AFTER_STEP_ITERATION, Checkpoint.AFTER_STEP)) {
      checkpoints.add(FlowCheckpoint.withTransition(at, "flow-1", "PLACE_ORDER", "WAIT_FILL", null, flowState, Map.of()));
      checkpoints.add(FlowCheckpoint.withTransition(at, "flow-1", "WAIT_FILL", null, executeAt, flowState, Map.of()));
    }
    checkpoints.add(FlowCheckpoint.withTransition(
        Checkpoint.AFTER_STEP_ITERATION, "flow-1", "WAIT_FILL", "WAIT_FILL", executeAt, flowState, Map.of()));
    checkpoints.add(FlowCheckpoint.afterFlow("flow-1", flowState, Map.of()));
    checkpoints.add(FlowCheckpoint.flowException("flow-1", "java.lang.IllegalStateException: boom", flowState, Map.of()));

    Set<Checkpoint> covered = EnumSet.noneOf(Checkpoint.class);
    for (FlowCheckpoint checkpoint : checkpoints) {
      FlowCheckpoint decoded = stateSerializer.deserializeCheckpoint(stateSerializer.serializeCheckpoint(checkpoint));
      assertEquals(checkpoint, decoded, checkpoint.toString());
      covered.add(checkpoint.at());
    }
    assertEquals(EnumSet.allOf(Checkpoint.class), covered);
  }

  @Test
  void checkpointTransitions() {
    StateRecord flowState = new StateRecord(new StateRecordHeader("OrderFlow", 1), Map.of());
    FlowCheckpoint terminal = FlowCheckpoint.withTransition(
        Checkpoint.AFTER_STEP_ITERATION, "flow-1", "WAIT_FILL", null, null, flowState, Map.of());
    assertTrue(terminal.isTerminal());
    assertTrue(terminal.leavesStep());
    assertNull(terminal.nextStep());
    FlowCheckpoint sameStep = FlowCheckpoint.withTransition(
        Checkpoint.AFTER_TRANSIT, "flow-1", "S", "S", null, flowState, Map.of());
    assertFalse(sameStep.isTerminal());
    assertFalse(sameStep.leavesStep());
    assertTrue(FlowCheckpoint.withTransition(
        Checkpoint.AFTER_STEP, "flow-1", "S", "T", null, flowState, Map.of()).leavesStep());
    assertFalse(FlowCheckpoint.atStep(Checkpoint.BEFORE_STEP_ITERATION, "flow-1", "S", flowState, Map.of()).isTerminal());

    assertThrows(IllegalArgumentException.class, () -> FlowCheckpoint.withTransition(
        Checkpoint.AFTER_STEP, "flow-1", "S", "S", null, flowState, Map.of()));
    assertThrows(IllegalArgumentException.class, () -> FlowCheckpoint.withTransition(
        Checkpoint.BEFORE_STEP, "flow-1", "S", "T", null, flowState, Map.of()));
    assertThrows(IllegalArgumentException.class, () -> FlowCheckpoint.atStep(
        Checkpoint.AFTER_TRANSIT, "flow-1", "S", flowState, Map.of()));
    assertThrows(IllegalArgumentException.class, () -> FlowCheckpoint.atStep(
        Checkpoint.BEFORE_FLOW, "flow-1", "S", flowState, Map.of()));
  }

  @Test
  void checkpointRejectsInvalidRecords() {
    String state = "\"flowState\":{\"type\":\"T\",\"version\":1,\"fields\":{}},\"eventProfileStates\":{}";
    for (String invalid : List.of(
        "{" + state + "}",
        "{\"flowId\":\"f\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"NOPE\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"AFTER_EXEC\",\"step\":\"S\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"BEFORE_TRANSIT\",\"step\":\"S\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"BEFORE_STEP_ITERATION\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"BEFORE_EXEC\",\"step\":\"S\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"BEFORE_STEP_ITERATION\",\"step\":\"S\",\"executeAt\":\"2026-12-01T10:15:30Z\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"BEFORE_FLOW\",\"step\":\"S\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"AFTER_STEP_ITERATION\",\"step\":\"S\",\"error\":\"e\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"AFTER_TRANSIT\",\"nextStep\":\"T\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"AFTER_STEP_ITERATION\",\"step\":\"S\",\"executeAt\":\"x\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"AFTER_STEP\",\"step\":\"S\",\"nextStep\":\"S\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"BEFORE_STEP\",\"step\":\"S\",\"nextStep\":\"T\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"AFTER_FLOW\",\"step\":\"S\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"FLOW_EXCEPTION\"," + state + "}",
        "{\"flowId\":\"f\",\"at\":\"BEFORE_FLOW\"}")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> stateSerializer.deserializeCheckpoint(invalid.getBytes(StandardCharsets.UTF_8)),
          invalid);
    }
  }
}
