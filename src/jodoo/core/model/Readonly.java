package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a public model method as read-only for RPC calls (Odoo
 * {@code @api.readonly}): the RPC dispatch runs the call in a read-only
 * environment where record writes, creates, unlinks and non-read SQL fail.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Readonly {
}
