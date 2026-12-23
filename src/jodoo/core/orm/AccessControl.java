package jodoo.core.orm;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * SPI hook for model, field and record access control. Env calls these methods
 * only when an implementation is attached and the caller is not superuser;
 * implementations live outside orm (jodoo.core.ir.AclService) to preserve the
 * unidirectional package dependency direction.
 */
public interface AccessControl {
    /** Enforces model-level ir.model.access rights for read/write/create/unlink. */
    void checkModel(Env env, String model, String mode);

    /** Enforces field-level groups on an explicit field list (read/write/create). */
    void checkFields(Env env, String model, Collection<String> fields, String mode);

    /** Returns the field names visible for read on the given model. */
    Set<String> visibleFields(Env env, String model);

    /** Enforces record-level ir.rule domains on all target record ids. */
    void checkRecords(Env env, String model, Collection<Integer> ids, String mode);

    /** Enforces record-level create rules on a newly inserted record id. */
    void checkCreate(Env env, String model, int id);

    /** Returns the combined rule domain for read/write/create/unlink (empty means TRUE). */
    List<Object> ruleDomain(Env env, String model, String mode);

    /** Enforces field visibility on leaf field names used inside a search domain. */
    default void checkDomainFields(Env env, String model, List<Object> domain) {
        Set<String> allowed = visibleFields(env, model);
        for (Object token : domain == null ? List.of() : domain) {
            if (!(token instanceof Collection<?> leaf) || leaf.size() != 3) continue;
            String field = String.valueOf(leaf.iterator().next());
            if (!field.equals("id") && !allowed.contains(field))
                throw new AccessError(model, "read", env.uid, List.of());
        }
    }
}
