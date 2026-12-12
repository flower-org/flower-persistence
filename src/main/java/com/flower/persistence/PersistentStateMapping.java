package com.flower.persistence;

import com.flower.anno.event.EventProfileContainer;
import com.flower.anno.flow.FlowType;
import com.flower.anno.flow.Init;
import com.flower.anno.flow.State;
import com.flower.persistence.anno.Persist;
import com.flower.persistence.anno.PersistField;
import com.flower.persistence.anno.Persistent;
import com.flower.persistence.json.JsonStateSerializer;
import com.google.common.reflect.TypeToken;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;

/**
 * How one {@link Persistent} Flow or EventProfile type is saved: its record name and version, its {@link
 * StateSerializer}, and its saved fields, each with its {@link FieldSerializer}. Read from the annotations once
 * per type, and cached.
 *
 * <p>Saved fields follow Flower's {@code @State} inheritance, not Java's: a Flow's own {@code @State} fields
 * and those inherited through {@code @FlowType(extendz)} (a child's {@code @State} name shadows its parent's);
 * an EventProfile's declared ones only. Of those, the {@link Persist} ones and those listed in {@link
 * Persistent#persist()} are saved.
 *
 * <p>See docs/persistence.md, "Annotations".
 */
public final class PersistentStateMapping {
  private static final Map<Class<?>, Optional<PersistentStateMapping>> MAPPINGS = new ConcurrentHashMap<>();
  private static final Map<Class<?>, Object> SERIALIZERS = new ConcurrentHashMap<>();

  /** A saved field. */
  static final class SavedField {
    final String name;
    final Field field;
    /** The field's type resolved against the mapped class, e.g. String for a base class's T. */
    final Type type;
    final FieldSerializer serializer;

    SavedField(String name, Field field, Type type, FieldSerializer serializer) {
      this.name = name;
      this.field = field;
      this.type = type;
      this.serializer = serializer;
    }
  }

  private final Class<?> type;
  private final StateRecordHeader header;
  private final StateSerializer serializer;
  private final List<SavedField> fields;

  private PersistentStateMapping(
      Class<?> type, StateRecordHeader header, StateSerializer serializer, List<SavedField> fields) {
    this.type = type;
    this.header = header;
    this.serializer = serializer;
    this.fields = fields;
  }

  /**
   * @param type a Flow or EventProfile type
   * @return how the type is saved, or null if it isn't {@link Persistent}
   * @throws IllegalStateException if its persistence annotations are invalid
   */
  @Nullable
  public static PersistentStateMapping of(Class<?> type) {
    return MAPPINGS.computeIfAbsent(type, t -> Optional.ofNullable(create(t))).orElse(null);
  }

  /** The Flow or EventProfile type. */
  public Class<?> type() {
    return type;
  }

  /** Record name ({@code @FlowType} / {@code @EventProfileContainer} name) and version. */
  public StateRecordHeader header() {
    return header;
  }

  /** The type's state serializer: the closest one set along the class chain, or JSON. */
  public StateSerializer serializer() {
    return serializer;
  }

  /** {@code @State} names of the saved fields. */
  public List<String> fieldNames() {
    List<String> names = new ArrayList<>();
    for (SavedField field : fields) {
      names.add(field.name);
    }
    return names;
  }

  /**
   * Reads the saved fields of {@code state}.
   *
   * @param state an instance of {@link #type()}
   * @return the fields, each serialized by its {@link FieldSerializer}
   */
  public StateRecord capture(Object state) {
    Map<String, byte[]> values = new LinkedHashMap<>();
    for (SavedField field : fields) {
      Object value = get(field, state);
      values.put(field.name, value == null ? null : field.serializer.serialize(value));
    }
    return new StateRecord(header, values);
  }

  /**
   * Sets the saved fields of {@code state} from {@code record}. Fields missing from the record (e.g. added in a
   * later version) keep their values.
   *
   * @param state an instance of {@link #type()}
   * @param record a record of this type
   * @throws IllegalArgumentException if the record is of another type, or of a newer version
   */
  public void restore(Object state, StateRecord record) {
    StateRecordHeader recordHeader = record.header();
    if (!recordHeader.typeName().equals(header.typeName())) {
      throw new IllegalArgumentException("Record of [" + recordHeader + "] can't be restored into [" + header + "]");
    }
    if (recordHeader.version() > header.version()) {
      throw new IllegalArgumentException(
          "Record of [" + recordHeader + "] is newer than the code's [" + header + "]");
    }
    for (SavedField field : fields) {
      if (record.hasField(field.name)) {
        byte[] bytes = record.field(field.name);
        set(field, state, bytes == null ? null : field.serializer.deserialize(bytes, field.type));
      }
    }
  }

  /** {@code @FlowType(name)}, or the class's canonical name, as Flower names Flow types. */
  public static String flowTypeName(Class<?> flowType) {
    FlowType annotation = Objects.requireNonNull(flowType.getAnnotation(FlowType.class), "Not a Flow: " + flowType);
    return nameOr(annotation.name(), flowType);
  }

  /** {@code @EventProfileContainer(name)}, or the class's canonical name, as Flower names EventProfiles. */
  public static String eventProfileName(Class<?> eventProfileType) {
    EventProfileContainer annotation =
        Objects.requireNonNull(
            eventProfileType.getAnnotation(EventProfileContainer.class), "Not an EventProfile: " + eventProfileType);
    return nameOr(annotation.name(), eventProfileType);
  }

  // ---------------- Reading the annotations ----------------

  @Nullable
  static PersistentStateMapping create(Class<?> type) {
    if (type.getAnnotation(Persistent.class) == null) {
      return null;
    }
    boolean isFlow = type.isAnnotationPresent(FlowType.class);
    if (!isFlow && !type.isAnnotationPresent(EventProfileContainer.class)) {
      throw new IllegalStateException(
          "@Persistent type [" + type.getName() + "] is neither a @FlowType nor an @EventProfileContainer");
    }
    String name = isFlow ? flowTypeName(type) : eventProfileName(type);

    // Flower's @State chain: the Flow and its @FlowType(extendz) parents; an EventProfile only
    List<Class<?>> stateChain = isFlow ? flowChain(type) : List.of(type);

    // Persistence annotations on a Java superclass outside that chain would be silently ignored, as Flower
    // ignores its @State fields: e.g. a forgotten @FlowType(extendz), or an EventProfile extending another class
    for (Class<?> c = type.getSuperclass(); c != null && c != Object.class; c = c.getSuperclass()) {
      if (!stateChain.contains(c) && hasPersistenceAnnotations(c)) {
        throw new IllegalStateException(
            String.format(
                "[%s] inherits persistence annotations from [%s], outside Flower's @State inheritance: %s",
                type.getName(),
                c.getName(),
                isFlow
                    ? "a Flow inherits @State only through @FlowType(extendz = ...)"
                    : "an EventProfile inherits no @State; declare them on it"));
      }
    }

    // version from the closest @Persistent; serializer from the closest one that sets it
    Integer version = null;
    Class<? extends StateSerializer> serializerType = null;
    List<Persistent> persistentChain = new ArrayList<>();
    for (Class<?> c : stateChain) {
      Persistent persistent = c.getDeclaredAnnotation(Persistent.class);
      if (persistent == null) {
        continue;
      }
      persistentChain.add(persistent);
      if (version == null) {
        version = persistent.version();
      }
      if (serializerType == null && persistent.serializer() != StateSerializer.class) {
        serializerType = persistent.serializer();
      }
    }
    // Non-null: the type is @Persistent, and a @Persistent outside the chain was rejected above
    int typeVersion = Objects.requireNonNull(version);
    if (typeVersion < 1) {
      throw new IllegalStateException(
          String.format("@Persistent(version) of [%s] must be at least 1: %d", type.getName(), typeVersion));
    }
    StateSerializer serializer =
        (StateSerializer) instance(serializerType == null ? JsonStateSerializer.class : serializerType);

    Map<String, Field> stateFields = new LinkedHashMap<>();
    for (Class<?> c : stateChain) {
      for (Field field : c.getDeclaredFields()) {
        if (field.isAnnotationPresent(Persist.class) && !field.isAnnotationPresent(State.class)) {
          throw new IllegalStateException(
              String.format("@Persist field [%s] of [%s] isn't a @State field", field.getName(), c.getName()));
        }
      }
      for (Map.Entry<String, Field> entry : declaredStateFields(c).entrySet()) {
        // A child's @State name shadows its parent's, as in Flower
        stateFields.putIfAbsent(entry.getKey(), entry.getValue());
      }
    }

    Map<String, SavedField> saved = new LinkedHashMap<>();
    for (Map.Entry<String, Field> entry : stateFields.entrySet()) {
      Persist persist = entry.getValue().getAnnotation(Persist.class);
      if (persist != null) {
        saved.put(entry.getKey(), savedField(type, entry.getKey(), entry.getValue(), persist.serializer()));
      }
    }
    for (Persistent persistent : persistentChain) {
      for (PersistField listed : persistent.persist()) {
        Field field = stateFields.get(listed.name());
        if (field == null) {
          throw new IllegalStateException(
              String.format(
                  "@PersistField [%s] of [%s] names no @State field of it (or inherited through @FlowType(extendz))",
                  listed.name(), type.getName()));
        }
        if (saved.containsKey(listed.name())) {
          throw new IllegalStateException(
              String.format(
                  "Field [%s] of [%s] is saved twice (@Persist / @PersistField)", listed.name(), type.getName()));
        }
        saved.put(listed.name(), savedField(type, listed.name(), field, listed.serializer()));
      }
    }
    return new PersistentStateMapping(
        type,
        new StateRecordHeader(name, typeVersion),
        serializer,
        Collections.unmodifiableList(new ArrayList<>(saved.values())));
  }

  static boolean hasPersistenceAnnotations(Class<?> c) {
    if (c.getDeclaredAnnotation(Persistent.class) != null) {
      return true;
    }
    for (Field field : c.getDeclaredFields()) {
      if (field.isAnnotationPresent(Persist.class)) {
        return true;
      }
    }
    return false;
  }

  /** The Flow and its @FlowType(extendz) parents, closest first. */
  static List<Class<?>> flowChain(Class<?> flowType) {
    List<Class<?>> chain = new ArrayList<>();
    for (Class<?> c = flowType; c != null && c != void.class; ) {
      chain.add(c);
      FlowType annotation = c.getDeclaredAnnotation(FlowType.class);
      c = annotation == null ? null : annotation.extendz();
    }
    return chain;
  }

  /** @State fields declared by {@code type} itself, by @State name. */
  static Map<String, Field> declaredStateFields(Class<?> type) {
    Map<String, Field> fields = new LinkedHashMap<>();
    for (Field field : type.getDeclaredFields()) {
      State state = field.getAnnotation(State.class);
      if (state != null) {
        fields.put(nameOr(state.name(), field.getName()), field);
      }
    }
    return fields;
  }

  static SavedField savedField(
      Class<?> type, String name, Field field, Class<? extends FieldSerializer> serializerType) {
    if (Modifier.isStatic(field.getModifiers())) {
      throw new IllegalStateException(
          String.format("Saved field [%s] of [%s] can't be static", name, type.getName()));
    }
    State state = field.getAnnotation(State.class);
    if (state != null && state.init() == Init.INJECTED) {
      throw new IllegalStateException(
          String.format(
              "Saved field [%s] of [%s] is @State(init = INJECTED): injected dependencies are resources, not "
                  + "state, and are injected again on resume",
              name, type.getName()));
    }
    field.setAccessible(true);
    // Generic fields of a base class (T, List<T>) resolved against the concrete class
    Type resolved = TypeToken.of(type).resolveType(field.getGenericType()).getType();
    return new SavedField(name, field, resolved, (FieldSerializer) instance(serializerType));
  }

  /** Serializers are stateless, so one shared instance per class. */
  static Object instance(Class<?> serializerType) {
    return SERIALIZERS.computeIfAbsent(
        serializerType,
        t -> {
          try {
            Constructor<?> constructor = t.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
          } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Serializer [" + t.getName() + "] needs a no-arg constructor", e);
          }
        });
  }

  static String nameOr(String name, Class<?> type) {
    if (!name.trim().isEmpty()) {
      return name;
    }
    String canonicalName = type.getCanonicalName();
    return canonicalName != null ? canonicalName : type.getName();
  }

  static String nameOr(String name, String otherwise) {
    return name.trim().isEmpty() ? otherwise : name;
  }

  @Nullable
  static Object get(SavedField field, Object state) {
    try {
      return field.field.get(state);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Can't read field [" + field.name + "]", e);
    }
  }

  static void set(SavedField field, Object state, @Nullable Object value) {
    try {
      field.field.set(state, value);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Can't set field [" + field.name + "]", e);
    }
  }
}
