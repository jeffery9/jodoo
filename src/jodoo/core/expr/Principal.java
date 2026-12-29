package jodoo.core.expr;

import java.util.List;

/**
 * Caller identity hooks for domain leaves that evaluate access control or comodel
 * record rules independently of the read view used to load field values.
 * Implemented by {@code orm.Env} without introducing an {@code expr -> orm} import.
 */
public interface Principal {
    /** Combined record-rule domain for the model/mode of this principal; empty when unrestricted. */
    List<Object> ruleDomain(String model, String mode);

    /** Whether this principal may perform the access mode on an existing record id. */
    boolean hasAccess(String model, int id, String mode);

    /** Unrestricted principal used for superuser evaluation and {@code any!} subdomains. */
    Principal UNRESTRICTED = new Principal() {
        @Override public List<Object> ruleDomain(String model, String mode) { return List.of(); }
        @Override public boolean hasAccess(String model, int id, String mode) { return true; }
    };
}
