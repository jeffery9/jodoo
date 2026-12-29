package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a public model method as private: it stays callable from Java model
 * code and typed facades but is rejected at the RPC boundary (Odoo
 * {@code @api.private}).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Private {
}
