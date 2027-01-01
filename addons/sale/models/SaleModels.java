package jodoo.addons.sale.models;

import jodoo.core.module.AddonCode;
import jodoo.core.orm.Record;

import java.util.List;

/** Compiled Java entry point for the minimal {@code sale} addon. */
public final class SaleModels implements AddonCode {
    @Override
    public String addon() { return "sale"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return List.of(SaleOrder.class, SaleOrderLine.class);
    }
}
