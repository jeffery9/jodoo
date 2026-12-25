package jodoo.core.meta;

import jodoo.core.store.Cursor;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Execution surface exposed by the ORM to method-chain layers. Declared in
 * {@code meta} so metadata composition and {@link Method} implementations do
 * not depend on {@code orm.Env}; implemented by the ORM execution context.
 */
public interface CallContext {
    int SUPERUSER_ID = 1;

    int uid();
    boolean hasAcl();
    /** Immutable Odoo-style execution context (active_test, default_*, lang, ...). */
    default Map<String, Object> context() { return Map.of(); }
    /** Odoo-style SQL cursor bound to the active environment, or null for non-SQL stores. */
    default Cursor cr() { return null; }
    void checkAccess(String model, String access) throws Exception;

    Object read(String model, int id, String field);
    List<Integer> ids(String model);
    List<Map<String, Object>> read(String model, List<Integer> ids, List<String> fields);
    int create(String model, Map<String, Object> vals) throws Exception;
    void write(String model, Collection<Integer> ids, Map<String, Object> vals) throws Exception;
    void unlink(String model, Collection<Integer> ids);

    /** Search with either a {@code Query} object or a domain list. */
    List<Integer> search(String model, Object queryOrDomain);
    /** Search/read with either a {@code Query} object or a domain list. */
    List<Map<String, Object>> searchRead(String model, Object queryOrDomain, List<String> fields);
    /** Group read with a {@code Query} object. */
    List<Map<String, Object>> readGroup(String model, Object query,
                                        List<String> groupBy, List<String> aggregates);
    Object invoke(String model, Collection<Integer> ids, String method, Object... args) throws Exception;
    /** Executes the implicit bottom ORM CRUD layer reached by {@link Call#invokeSuper}. */
    Object invokeBase(String model, List<Integer> ids, String method, Object... args) throws Exception;
}
