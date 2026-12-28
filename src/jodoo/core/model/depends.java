package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares compute dependencies (Odoo {@code @api.depends}) for the public
 * instance no-argument compute method it annotates. Each entry is a field name
 * or dotted relation path such as {@code partner_id.name}; the compiler merges
 * these paths into the {@code depends} metadata of every field whose
 * {@link Field#computeMethod} names the annotated method, reusing the existing
 * compute triggers, topological rank, dotted/{-@code _inherits} propagation and
 * cycle detection.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface depends {
    String[] value();
}
