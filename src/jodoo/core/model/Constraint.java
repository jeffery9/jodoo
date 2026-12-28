package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a public instance model method as a record constraint watching the named
 * fields. The compiler registers the method as a {@code RECORD} layer and adds
 * a {@code jodoo.core.meta.Constraint} on the owning model or extension.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Constraint {
    String[] value();
}
