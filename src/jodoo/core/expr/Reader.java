package jodoo.core.expr;

import jodoo.core.meta.Model;

/**
 * Minimal read-only record access needed by expression and domain evaluation.
 * Implemented by {@code orm.Env} without introducing an {@code expr → orm} import.
 */
public interface Reader {
    Model model(String name);
    Object read(String model, int id, String field);
}
