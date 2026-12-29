package jodoo.core.expr;

import jodoo.core.meta.Model;

import java.util.List;
import java.util.Map;

/**
 * Minimal read-only record access needed by expression and domain evaluation.
 * Implemented by {@code orm.Env} without introducing an {@code expr → orm} import.
 */
public interface Reader {
    Model model(String name);
    Object read(String model, int id, String field);
    /** All stored record ids of a model, used for hierarchical domain evaluation. */
    List<Integer> ids(String model);
    /** Optional call context carrying timezone and language keys. */
    default Map<String, Object> context() { return Map.of(); }
}
