package jodoo.core.meta;

import java.util.ArrayList;
import java.util.List;

/** Declarative model-level unique constraint metadata. */
public record SqlConstraintDef(String name, List<String> fields, String message) {
    public SqlConstraintDef {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("sql constraint name is required");
        List<String> copy = new ArrayList<>();
        if (fields != null) for (String f : fields) if (f != null) copy.add(f);
        if (copy.isEmpty())
            throw new IllegalArgumentException("sql constraint requires fields: " + name);
        fields = List.copyOf(copy);
        message = message == null ? "" : message;
    }

    public SqlConstraintDef(String name, String... fields) {
        this(name, List.of(fields == null ? new String[0] : fields), "");
    }
}
