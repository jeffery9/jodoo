package jodoo.core.meta;

/**
 * Declared dispatch kind of a model method layer, the metadata equivalent of
 * Odoo's {@code @api.model} distinction. Java method bodies are never serialized
 * into the meta-model (invariant 11); only this enum travels with the layer.
 */
public enum MethodKind {
    /** Legacy layer with no declared kind; dispatchers keep their permissive behavior. */
    UNDECLARED,
    /** Model-level method: one dispatch with an empty recordset, no {@code self} field reads. */
    MODEL,
    /** Record-level method: dispatch on the caller's non-empty recordset. */
    RECORD
}
