package jodoo.addons.purchase.models;

import jodoo.core.module.AddonCode;
import jodoo.core.orm.Record;

import java.util.List;

/** Compiled Java entry point for the minimal {@code purchase} addon. */
public final class PurchaseModels implements AddonCode {
    @Override
    public String addon() { return "purchase"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return List.of(PurchaseOrder.class, PurchaseOrderLine.class);
    }
}
