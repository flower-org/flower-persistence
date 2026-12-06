package com.flower.persistence.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.flower.persistence.FieldSerializer;
import java.io.IOException;
import java.lang.reflect.Type;
import java.util.Objects;

/**
 * Default {@link FieldSerializer}: the field's value as JSON (UTF-8), using Jackson.
 *
 * <p>The default mapper supports {@code java.time} types, written as ISO-8601 strings. To use another
 * mapper with {@code @Persist}, subclass it with a no-arg constructor that passes the mapper to {@link
 * #JsonFieldSerializer(ObjectMapper)}.
 */
public class JsonFieldSerializer implements FieldSerializer {
  private static final ObjectMapper DEFAULT_MAPPER = createDefaultMapper();

  private final ObjectMapper mapper;

  public JsonFieldSerializer() {
    this(DEFAULT_MAPPER);
  }

  public JsonFieldSerializer(ObjectMapper mapper) {
    this.mapper = Objects.requireNonNull(mapper);
  }

  public static ObjectMapper createDefaultMapper() {
    return JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .build();
  }

  @Override
  public byte[] serialize(Object value) {
    try {
      return mapper.writeValueAsBytes(value);
    } catch (IOException e) {
      throw new IllegalStateException("Can't serialize value of type [" + value.getClass() + "] to JSON", e);
    }
  }

  @Override
  public Object deserialize(byte[] bytes, Type fieldType) {
    Object value;
    try {
      value = mapper.readValue(bytes, mapper.getTypeFactory().constructType(fieldType));
    } catch (IOException e) {
      throw new IllegalArgumentException("Can't deserialize value of type [" + fieldType + "] from JSON", e);
    }
    if (value == null) {
      throw new IllegalArgumentException("Deserialized value of type [" + fieldType + "] is null");
    }
    return value;
  }
}
