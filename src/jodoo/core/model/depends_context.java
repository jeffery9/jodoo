package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the context keys a non-stored compute method depends on (Odoo
 * {@code @api.depends_context}). The compiler records the keys on the owning
 * model or extension; the compute is re-evaluated whenever those context keys
 * change on the calling environment.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface depends_context {
    String[] value();
}
