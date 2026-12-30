package jodoo.core.http;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Odoo-compatible {@code @http.route} declaration for Java controller methods.
 *
 * <p>Member names and defaults mirror Odoo's {@code http.route}: {@code route},
 * {@code type}, {@code auth}, {@code methods}, {@code csrf}, {@code website} and
 * {@code static}. {@code value} is a Java-friendly alias for the positional
 * route path.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface route {
    String value() default "";

    String route() default "";

    String type() default "http";

    String auth() default "user";

    String[] methods() default {"GET"};

    boolean csrf() default true;

    boolean website() default false;

    boolean static_route() default false;
}
