package jodoo.addons.account.models;

import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;

import java.util.List;

/** Compatibility projection of the compiled JDM account model classes. */
public final class AccountDefs {
    private AccountDefs() {}

    public static List<ModelDef> defs() {
        return ModelClassCompiler.compile("account", AccountModels.classes());
    }
}
