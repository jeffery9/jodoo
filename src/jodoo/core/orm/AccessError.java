package jodoo.core.orm;

import java.util.List;

/** Raised when a model ACL, field group restriction or record rule denies access. */
public final class AccessError extends RuntimeException {
    public final String model;
    public final String mode;
    public final int uid;
    public final List<String> allowedGroups;

    public AccessError(String model, String mode, int uid, List<String> allowedGroups) {
        super(message(model, mode, uid, allowedGroups));
        this.model = model;
        this.mode = mode;
        this.uid = uid;
        this.allowedGroups = List.copyOf(allowedGroups);
    }

    private static String message(String model, String mode, int uid, List<String> groups) {
        String base = "Access denied: uid " + uid + " is not allowed to " + mode + " " + model;
        return groups.isEmpty() ? base + " (no group currently allows this operation)."
                : base + ". Allowed groups: " + String.join(", ", groups) + ".";
    }
}
