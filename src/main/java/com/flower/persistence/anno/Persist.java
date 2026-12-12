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
 * <p>Allowed only on non-static, non-{@code @State(init = Init.INJECTED)} {@code @State} fields, in a class
 * that is {@link Persistent} (directly, or inherited from a superclass); anywhere else it's an error, which
 * catches a forgotten {@link Persistent}.
 * Fields of a class that isn't persistent (e.g. an abstract base Flow with non-persistent subclasses too, or a
 * class from a library) are listed in the persistent subclass's {@link Persistent#persist()} instead.
 *
 * <p>{@code final} fields are restored too (by reflection), unless initialized with a compile-time constant
 * (e.g. {@code final String symbol = "BTC";}): Java inlines those where they're read, so code would keep seeing
 * the constant after a resume. Set {@code final} saved fields in a constructor instead.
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
