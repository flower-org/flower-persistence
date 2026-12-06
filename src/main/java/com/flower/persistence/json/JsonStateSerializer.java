package com.flower.persistence.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flower.persistence.ResumePoint;
import com.flower.persistence.FlowCheckpoint;
import com.flower.persistence.StateRecordHeader;
import com.flower.persistence.StateRecord;
import com.flower.persistence.StateSerializer;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * Default {@link StateSerializer}: states and checkpoints as JSON objects, readable whenever their parts are
 * JSON.
 *
 * <p>State:
 *
 * <pre>{@code
 * {"type":"OrderFlow","version":1,"fields":{
 *   "symbol":{"json":"BTC-USDT"},      // field bytes that are JSON are embedded as JSON
 *   "key":{"base64":"AAEC/w=="},       // other bytes (protobuf, encrypted, ...) as base64
 *   "cache":null}}                     // null field
 * }</pre>
 *
 * <p>Checkpoint, with EventProfile states embedded the same way as fields:
 *
 * <pre>{@code
 * {"flowId":"...","resumePoint":"AFTER_STEP","step":"PLACE_ORDER","nextStep":"WAIT_FILL",
 *  "executeAt":"2026-12-01T10:15:30Z",
 *  "flowState":{"type":"OrderFlow","version":1,"fields":{...}},
 *  "eventProfileStates":{"Metrics":{"json":{"type":"Metrics","version":1,"fields":{...}}}}}
 * }</pre>
 *
 * <p>Bytes are embedded as JSON only if writing the parsed JSON back reproduces exactly the same bytes (e.g.
 * no extra whitespace); otherwise they're stored as base64. So deserializing always returns the original
 * bytes.
 */
public class JsonStateSerializer implements StateSerializer {
  static final String TYPE = "type";
  static final String VERSION = "version";
  static final String FIELDS = "fields";
  static final String JSON = "json";
  static final String BASE64 = "base64";

  static final String FLOW_ID = "flowId";
  static final String RESUME_POINT = "resumePoint";
  static final String STEP = "step";
  static final String NEXT_STEP = "nextStep";
  static final String ERROR = "error";
  static final String EXECUTE_AT = "executeAt";
  static final String FLOW_STATE = "flowState";
  static final String EVENT_PROFILE_STATES = "eventProfileStates";

  private final ObjectMapper mapper = JsonMapper.builder().build();

  // ---------------- State ----------------

  @Override
  public byte[] serializeState(StateRecord state) {
    return write(stateToJson(state), "state " + state);
  }

  @Override
  public StateRecord deserializeState(byte[] bytes) {
    return stateFromJson(read(bytes, "State"), "State");
  }

  ObjectNode stateToJson(StateRecord state) {
    ObjectNode root = mapper.createObjectNode();
    root.put(TYPE, state.header().typeName());
    root.put(VERSION, state.header().version());
    ObjectNode fields = root.putObject(FIELDS);
    for (Map.Entry<String, byte[]> entry : state.fields().entrySet()) {
      byte[] bytes = entry.getValue();
      if (bytes == null) {
        fields.putNull(entry.getKey());
      } else {
        fields.set(entry.getKey(), embed(bytes));
      }
    }
    return root;
  }

  StateRecord stateFromJson(JsonNode root, String what) {
    String type = requiredText(root, TYPE, what);
    JsonNode version = root.get(VERSION);
    if (version == null || !version.isInt()) {
      throw new IllegalArgumentException(what + " has no [" + VERSION + "] integer");
    }
    JsonNode fieldsNode = requiredObject(root, FIELDS, what);

    Map<String, byte[]> fields = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> entry : fieldsNode.properties()) {
      JsonNode value = entry.getValue();
      fields.put(entry.getKey(), value.isNull() ? null : unembed(value, "Field [" + entry.getKey() + "]"));
    }
    return new StateRecord(new StateRecordHeader(type, version.asInt()), fields);
  }

  // ---------------- Checkpoint ----------------

  @Override
  public byte[] serializeCheckpoint(FlowCheckpoint checkpoint) {
    ObjectNode root = mapper.createObjectNode();
    root.put(FLOW_ID, checkpoint.flowId());
    root.put(RESUME_POINT, checkpoint.resumePoint().name());
    putIfNotNull(root, STEP, checkpoint.step());
    putIfNotNull(root, NEXT_STEP, checkpoint.nextStep());
    Instant executeAt = checkpoint.executeAt();
    putIfNotNull(root, EXECUTE_AT, executeAt == null ? null : executeAt.toString());
    putIfNotNull(root, ERROR, checkpoint.error());
    root.set(FLOW_STATE, stateToJson(checkpoint.flowState()));
    ObjectNode profiles = root.putObject(EVENT_PROFILE_STATES);
    for (Map.Entry<String, byte[]> entry : checkpoint.eventProfileStates().entrySet()) {
      profiles.set(entry.getKey(), embed(entry.getValue()));
    }
    return write(root, "checkpoint " + checkpoint);
  }

  @Override
  public FlowCheckpoint deserializeCheckpoint(byte[] bytes) {
    String what = "Checkpoint";
    JsonNode root = read(bytes, what);
    String flowId = requiredText(root, FLOW_ID, what);
    String resumePointName = requiredText(root, RESUME_POINT, what);
    String step = optionalText(root, STEP, what);
    String nextStep = optionalText(root, NEXT_STEP, what);
    String error = optionalText(root, ERROR, what);
    String executeAtText = optionalText(root, EXECUTE_AT, what);
    StateRecord flowState = stateFromJson(requiredObject(root, FLOW_STATE, what), "Flow state");

    Map<String, byte[]> profileStates = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> entry : requiredObject(root, EVENT_PROFILE_STATES, what).properties()) {
      profileStates.put(entry.getKey(), unembed(entry.getValue(), "EventProfile [" + entry.getKey() + "]"));
    }

    Instant executeAt;
    try {
      executeAt = executeAtText == null ? null : Instant.parse(executeAtText);
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException(what + " has invalid [" + EXECUTE_AT + "]: " + executeAtText, e);
    }

    ResumePoint resumePoint;
    try {
      resumePoint = ResumePoint.valueOf(resumePointName);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(what + " has unknown [" + RESUME_POINT + "]: " + resumePointName, e);
    }

    switch (resumePoint) {
      case CREATED:
        rejectPresent(what, resumePoint, STEP, step);
        rejectPresent(what, resumePoint, NEXT_STEP, nextStep);
        rejectPresent(what, resumePoint, EXECUTE_AT, executeAtText);
        rejectPresent(what, resumePoint, ERROR, error);
        return FlowCheckpoint.created(flowId, flowState, profileStates);
      case BEFORE_STEP:
        rejectPresent(what, resumePoint, NEXT_STEP, nextStep);
        rejectPresent(what, resumePoint, EXECUTE_AT, executeAtText);
        rejectPresent(what, resumePoint, ERROR, error);
        return FlowCheckpoint.beforeStep(flowId, require(what, resumePoint, STEP, step), flowState, profileStates);
      case AFTER_STEP:
        rejectPresent(what, resumePoint, ERROR, error);
        String finishedStep = require(what, resumePoint, STEP, step);
        return nextStep == null
            ? FlowCheckpoint.afterLastStep(flowId, finishedStep, executeAt, flowState, profileStates)
            : FlowCheckpoint.afterStep(flowId, finishedStep, nextStep, executeAt, flowState, profileStates);
      case FINISHED:
        rejectPresent(what, resumePoint, STEP, step);
        rejectPresent(what, resumePoint, NEXT_STEP, nextStep);
        rejectPresent(what, resumePoint, EXECUTE_AT, executeAtText);
        rejectPresent(what, resumePoint, ERROR, error);
        return FlowCheckpoint.finished(flowId, flowState, profileStates);
      case FAILED:
        rejectPresent(what, resumePoint, STEP, step);
        rejectPresent(what, resumePoint, NEXT_STEP, nextStep);
        rejectPresent(what, resumePoint, EXECUTE_AT, executeAtText);
        return FlowCheckpoint.failed(flowId, require(what, resumePoint, ERROR, error), flowState, profileStates);
    }
    throw new AssertionError("Unhandled resume point: " + resumePoint);
  }

  // ---------------- Helpers ----------------

  /** Embeds bytes as {"json": ...} if they're exact JSON, otherwise as {"base64": "..."}. */
  ObjectNode embed(byte[] bytes) {
    ObjectNode node = mapper.createObjectNode();
    JsonNode json = asExactJson(bytes);
    if (json != null) {
      node.set(JSON, json);
    } else {
      node.put(BASE64, Base64.getEncoder().encodeToString(bytes));
    }
    return node;
  }

  byte[] unembed(JsonNode node, String what) {
    JsonNode json = node.get(JSON);
    JsonNode base64 = node.get(BASE64);
    if (node.isObject() && node.size() == 1 && json != null) {
      return write(json, what);
    }
    if (node.isObject() && node.size() == 1 && base64 != null && base64.isTextual()) {
      try {
        return Base64.getDecoder().decode(base64.asText());
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(what + " is not valid base64", e);
      }
    }
    throw new IllegalArgumentException(
        what + " must be {\"" + JSON + "\": ...} or {\"" + BASE64 + "\": \"...\"}");
  }

  /** Parses the bytes as JSON, if writing that JSON back gives exactly the same bytes; null otherwise. */
  @Nullable
  JsonNode asExactJson(byte[] bytes) {
    if (bytes.length == 0) {
      return null;
    }
    try {
      JsonNode json = mapper.readTree(bytes);
      if (json != null && !json.isMissingNode() && Arrays.equals(mapper.writeValueAsBytes(json), bytes)) {
        return json;
      }
    } catch (IOException e) {
      // not JSON
    }
    return null;
  }

  byte[] write(JsonNode node, String what) {
    try {
      return mapper.writeValueAsBytes(node);
    } catch (IOException e) {
      throw new IllegalStateException("Can't write " + what + " as JSON", e);
    }
  }

  JsonNode read(byte[] bytes, String what) {
    JsonNode root;
    try {
      root = mapper.readTree(bytes);
    } catch (IOException e) {
      throw new IllegalArgumentException(what + " is not valid JSON", e);
    }
    if (root == null || !root.isObject()) {
      throw new IllegalArgumentException(what + " is not a JSON object");
    }
    return root;
  }

  static String requiredText(JsonNode root, String name, String what) {
    JsonNode node = root.get(name);
    if (node == null || !node.isTextual()) {
      throw new IllegalArgumentException(what + " has no [" + name + "] string");
    }
    return node.asText();
  }

  @Nullable
  static String optionalText(JsonNode root, String name, String what) {
    JsonNode node = root.get(name);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual()) {
      throw new IllegalArgumentException(what + " has non-string [" + name + "]");
    }
    return node.asText();
  }

  static JsonNode requiredObject(JsonNode root, String name, String what) {
    JsonNode node = root.get(name);
    if (node == null || !node.isObject()) {
      throw new IllegalArgumentException(what + " has no [" + name + "] object");
    }
    return node;
  }

  static void putIfNotNull(ObjectNode node, String name, @Nullable String value) {
    if (value != null) {
      node.put(name, value);
    }
  }

  static void rejectPresent(String what, ResumePoint resumePoint, String name, @Nullable Object value) {
    if (value != null) {
      throw new IllegalArgumentException(what + " at " + resumePoint + " can't have [" + name + "]");
    }
  }

  static String require(String what, ResumePoint resumePoint, String name, @Nullable String value) {
    if (value == null) {
      throw new IllegalArgumentException(what + " at " + resumePoint + " has no [" + name + "]");
    }
    return value;
  }
}
