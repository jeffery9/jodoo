package jodoo.core.orm;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Model;

import java.util.Collection;
import java.util.Iterator;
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

    /** Returns the field names writable by the caller on the given model. */
    default Set<String> writableFields(Env env, String model) {
        return visibleFields(env, model);
    }

    /** Enforces record-level ir.rule domains on all target record ids. */
    void checkRecords(Env env, String model, Collection<Integer> ids, String mode);

    /** Enforces record-level create rules on a newly inserted record id. */
    void checkCreate(Env env, String model, int id);

    /** Returns the combined rule domain for read/write/create/unlink (empty means TRUE). */
    List<Object> ruleDomain(Env env, String model, String mode);

    /** Enforces field visibility on leaf field names used inside a search domain. */
    default void checkDomainFields(Env env, String model, List<Object> domain) {
        checkDomainLeaves(env, model, domain, 0);
    }

    private void checkDomainLeaves(Env env, String model, List<?> domain, int depth) {
        if (depth > 128) throw new IllegalArgumentException("domain nesting too deep");
        Set<String> allowed = visibleFields(env, model);
        for (Object token : domain == null ? List.of() : domain) {
            if (!(token instanceof Collection<?> leaf) || leaf.size() != 3) continue;
            Iterator<?> it = leaf.iterator();
            String field = String.valueOf(it.next());
            String op = String.valueOf(it.next());
            Object expected = it.next();
            int dot = field.indexOf('.');
            String head = dot >= 0 ? field.substring(0, dot) : field;
            if (!head.equals("id") && !allowed.contains(head))
                throw new AccessError(model, "read", env.uid, List.of());
            if (("any".equals(op) || "not any".equals(op)
                    || "any!".equals(op) || "not any!".equals(op))
                    && expected instanceof List<?> subdomain) {
                String comodel = relationComodel(env, model, field);
                if (comodel != null) this.checkDomainLeaves(env, comodel, subdomain, depth + 1);
            }
        }
    }

    private static String relationComodel(Env env, String model, String field) {
        String current = model;
        for (String part : field.split("\\.", -1)) {
            Model m = env.reg.model(current);
            FieldDef f = m == null ? null : m.fields.get(part);
            if (f == null || !f.type.isRelational() || f.comodel == null) return null;
            current = f.comodel;
        }
        return current;
    }
}
