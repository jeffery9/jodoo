package jodoo.core.meta;

import jodoo.core.runtime.Call;

/** A method layer: a first-class Java function, never a generated model class. */
@FunctionalInterface
public interface Method {
    Object invoke(Call call, Object... args) throws Exception;
}
