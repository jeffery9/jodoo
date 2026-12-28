package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a public instance no-argument model method evaluated during onchange
 * for the named trigger fields. The compiler registers the method as a
 * {@code RECORD} layer and records the trigger metadata on the owning model or
 * extension; evaluation stages writes on a non-persisting overlay.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Onchange {
    String[] value();
}
