package jodoo.addons.document.models;

import jodoo.core.meta.Method;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.ModelDef;
import jodoo.core.module.AddonCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Compiled Java entry point for the {@code document} addon. */
public final class DocumentModels implements AddonCode {
    @Override
    public String addon() { return "document"; }

    @Override
    public List<ModelSpec> models() {
        List<ModelSpec> out = new ArrayList<>();
        for (ModelDef d : DocumentDefs.defs())
            out.add(new ModelSpec(d.name, d.recName, List.copyOf(d.fields), d.abstractModel));
        return out;
    }

    @Override
    public List<MethodSpec> methods() {
        List<MethodSpec> out = new ArrayList<>();
        for (ModelDef d : DocumentDefs.defs())
            for (Map.Entry<String, Method> e : d.methods.entrySet())
                out.add(new MethodSpec(d.name, e.getKey(), e.getValue(),
                        d.methodKinds.getOrDefault(e.getKey(), MethodKind.UNDECLARED)));
        return out;
    }
}
