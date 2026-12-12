package com.flower.persistence.anno;

import com.flower.persistence.FieldSerializer;
import com.flower.persistence.json.JsonFieldSerializer;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code @State} field as saved from the type level, see {@link Persistent#persist()}: for fields
 * inherited from a superclass that isn't {@link Persistent}, e.g. an abstract base Flow with non-persistent
 * subclasses too, or a class from a library. Same effect as {@link Persist} on the field.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface PersistField {
  /**
   * The field's {@code @State} name: a non-static, non-{@code @State(init = Init.INJECTED)} {@code @State}
   * field of the type, or inherited through {@code @FlowType(extendz)} (Flower's {@code @State} inheritance,
   * not Java's).
   *
   * @return {@code @State} name of the field
   */
  String name();

  /**
   * Serializer of the field's value, as in {@link Persist#serializer()}.
   *
   * @return field serializer class
   */
  Class<? extends FieldSerializer> serializer() default JsonFieldSerializer.class;
}
