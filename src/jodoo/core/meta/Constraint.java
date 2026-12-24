package jodoo.core.meta;

import java.util.List;

/** Runtime validation bound to a set of watched fields. */
public record Constraint(List<String> fields, String method) {
    public Constraint {
        fields = List.copyOf(fields);
    }
}
