package jodoo.addons.model_api_demo.models;

import jodoo.core.orm.Record;

/** Package-private non-model Java base class contributing a public compute method. */
abstract class PackageParentComputeBase<T extends PackageParentComputeBase<T>> extends Record<T> {
    public Double _compute_package_parent() { return 7.5; }
}
