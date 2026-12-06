package com.flower.persistence.anno;

import com.flower.persistence.FieldSerializer;
import com.flower.persistence.json.JsonFieldSerializer;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code @State} field of a {@link Persistent} type as saved. Fields without it aren't saved.
 *
 * <p>Allowed only on non-static {@code @State} fields of a {@link Persistent} type.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Persist {
  /**
   * Serializer of the field's value. Must have a no-arg constructor (it may be private); instances are
   * shared, so serializers must be stateless.
   *
   * @return field serializer class
   */
  Class<? extends FieldSerializer> serializer() default JsonFieldSerializer.class;
}
