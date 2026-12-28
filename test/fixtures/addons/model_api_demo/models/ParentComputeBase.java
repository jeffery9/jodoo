package jodoo.addons.model_api_demo.models;

import jodoo.core.orm.Record;

/** Non-model Java base class contributing a public compute method to subclasses. */
public abstract class ParentComputeBase<T extends ParentComputeBase<T>> extends Record<T> {
    public Double _compute_parent_total() { return 19.5; }
}
