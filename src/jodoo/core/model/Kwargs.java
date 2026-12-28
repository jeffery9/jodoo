package jodoo.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the trailing {@code Map<String,Object>} parameter of a model method as
 * the optional keyword-argument map. RPC {@code kwargs} and
 * {@code callKw(...)} forward into this parameter; methods without it reject
 * non-empty keyword arguments explicitly.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface Kwargs {
}
