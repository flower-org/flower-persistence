package com.flower.persistence.anno;

import com.flower.persistence.StateSerializer;
import com.flower.persistence.json.JsonStateSerializer;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a Flow type or an EventProfile type as persistable. Types without it can't be persisted.
 *
 * <p>Only {@code @State} fields annotated with {@link Persist} are saved. Other fields aren't: after a resume
 * they hold the value set by the type's no-arg constructor, so they must be {@code @Nullable}, primitive, or
 * initialized on creation (e.g. {@code final Runtime runtime = new Runtime();}, a holder of runtime state
 * restored with {@code @Resumed}).
 *
 * <p>Required on a persisted Flow type. Optional on EventProfiles: an EventProfile without it (e.g. a metrics
 * profile, or one from a library) isn't saved, and gets fresh state on resume. {@link Persist} fields in a type
 * without it are an error.
 *
 * <p>Persistent types need a no-arg constructor (it may be private): the persistence layer creates the
 * instance and sets the saved fields by reflection.
 *
 * <p>These rules are validated by the persistence layer, not by the engine.
 */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Persistent {
  /**
   * Version of the type's persisted form, stored in every record, so that records written by other code
   * versions can be detected (and migrated). Must be at least 1.
   *
   * @return version of the persisted form
   */
  int version() default 1;

  /**
   * Serializer of the type's state, and of checkpoints if the type is a Flow. Must have a no-arg
   * constructor (it may be private); instances are shared, so serializers must be stateless.
   *
   * @return state serializer class
   */
  Class<? extends StateSerializer> serializer() default JsonStateSerializer.class;
}
