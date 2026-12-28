package jodoo.core.model;

/**
 * Declares one named model-level unique constraint over stored scalar fields
 * through the static {@code _sql_constraints} attribute. The declaration is
 * validated and exposed as metadata; enforcement is provided by the parity
 * constraint phase.
 */
public record SqlConstraint(String name, String[] fields, String message) {
    public SqlConstraint(String name, String... fields) {
        this(name, fields, "");
    }
}
