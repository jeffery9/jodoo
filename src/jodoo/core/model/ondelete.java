package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a public instance no-argument unlink guard method (Odoo
 * {@code @api.ondelete}). Guard methods follow the {@code _unlink_if_*} or
 * {@code _unlink_except_*} naming convention and run before records are
 * deleted; throwing aborts the unlink. {@link #at_uninstall()} is mandatory
 * (like Odoo's keyword-only argument) and controls whether the guard also runs
 * during module uninstall cleanup.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ondelete {
    boolean at_uninstall();
}
