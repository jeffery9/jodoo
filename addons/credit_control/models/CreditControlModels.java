package jodoo.addons.credit_control.models;

import jodoo.core.module.AddonCode;
import jodoo.core.orm.Record;

import java.util.List;

/** Compiled Java entry point for the {@code credit_control} addon. */
public final class CreditControlModels implements AddonCode {
    @Override
    public String addon() { return "credit_control"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return List.of(CreditControlPolicy.class, SaleOrderCreditControl.class,
                SaleOrderLineCreditControl.class);
    }
}
