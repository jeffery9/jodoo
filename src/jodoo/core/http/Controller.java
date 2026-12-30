package jodoo.core.http;

/** Odoo-compatible {@code http.Controller} base class for addon HTTP endpoints. */
public abstract class Controller {
    /** Returns the request bound to the executing thread, or throws when called outside dispatch. */
    protected static request request() {
        return jodoo.core.http.request.current();
    }
}
