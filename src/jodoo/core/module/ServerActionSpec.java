package jodoo.core.module;

import jodoo.core.ir.ServerActionHandler;

import java.util.regex.Pattern;

/** One compiled Java server action handler exported by an addon package. */
public record ServerActionSpec(String name, ServerActionHandler handler) {
    private static final Pattern NAME =
            Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    public ServerActionSpec {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid server action handler name: " + name);
        if (handler == null)
            throw new IllegalArgumentException("server action handler is required: " + name);
    }
}
