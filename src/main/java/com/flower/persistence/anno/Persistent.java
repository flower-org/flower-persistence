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
 * <p>Only {@code @State} fields annotated with {@link Persist}, or listed in {@link #persist()}, are saved: the
 * type's own, and those inherited through {@code @FlowType(extendz)} (Flower's {@code @State} inheritance, not
 * Java's; EventProfiles inherit none). {@code @State(init = Init.INJECTED)} fields can't be saved. Unsaved
 * fields hold after resume whatever the type's no-arg constructor (or state factory) sets — except
 * {@code @State(init = Init.INJECTED)} fields, which should be left {@code null} for Dependency Injection to
 * fill when execution resumes — so they must be {@code @Nullable}, primitive, {@code @State(init =
 * Init.INJECTED)}, or initialized on creation (e.g. {@code final Runtime runtime = new Runtime();}, a holder of
 * per-Flow runtime state set up with {@code @RuntimeStateSetup}).
 *
 * <p>Required on a persisted Flow type. Optional on EventProfiles: an EventProfile without it (e.g. a metrics
 * profile, or one from a library) isn't saved, and gets fresh state on resume. {@link Persist} is allowed only in
 * a class that is {@code @Persistent} (directly, or inherited from a superclass). So an abstract base Flow with
 * both persistent and non-persistent subclasses doesn't use {@link Persist}: its persistent subclasses list the
 * base's fields in {@link #persist()}.
 *
 * <p>A subclass may declare its own {@code @Persistent}: {@link #version()} comes from the closest
 * {@code @Persistent} class in the chain, {@link #serializer()} from the closest one that sets it, and
 * {@link #persist()} is merged across all of them.
 *
 * <p>Persistent types need a no-arg constructor (it may be private): the persistence layer creates the
 * instance and sets the saved fields by reflection. Except EventProfiles registered with a state factory:
 * they're created with {@code FlowerEngine.newEventProfileState(type)}, which uses the factory.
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
   * <p>The default, {@code StateSerializer.class} itself, means "not set": the serializer is inherited from the
   * closest {@code @Persistent} superclass that sets one, or {@link JsonStateSerializer} if none does. So a
   * subclass declaring {@code @Persistent} (e.g. to set {@link #persist()}) keeps its parent's serializer.
   *
   * @return state serializer class, or {@code StateSerializer.class} - not set
   */
  Class<? extends StateSerializer> serializer() default StateSerializer.class;

  /**
   * More {@code @State} fields to save, by {@code @State} name: for fields inherited from a superclass that
   * isn't {@code @Persistent}, so can't use {@link Persist}. Each must name a non-static, non-{@code
   * @State(init = Init.INJECTED)} {@code @State} field of the type, or inherited through
   * {@code @FlowType(extendz)}, that isn't already {@link Persist}.
   *
   * <p>Merged across the class chain: when a subclass declares its own {@code @Persistent} (e.g. to bump
   * {@link #version()}), the {@code persist} entries of every {@code @Persistent} class in the chain are
   * collected, so the parent's entries aren't lost. A field named twice, in one array or across the chain, is
   * an error.
   *
   * @return fields to save, besides the {@link Persist} ones
   */
  PersistField[] persist() default {};
}
