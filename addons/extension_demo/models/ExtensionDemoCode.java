package jodoo.addons.extension_demo.models;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.module.AddonCode;

import java.util.List;

/** R43 demo: an in-place extension of the core {@code res.partner} model. */
public final class ExtensionDemoCode implements AddonCode {
    @Override public String addon() { return "extension_demo"; }

    @Override
    public List<ExtensionSpec> extensions() {
        return List.of(new ExtensionSpec("res.partner", null,
                List.of(FieldDef.of("loyalty_level", FieldType.INTEGER)
                        .defaultValue(0).build()), List.of()));
    }

    @Override
    public List<MethodSpec> methods() {
        return List.of(new MethodSpec("res.partner", "get_vat_label", (call, args) ->
                String.valueOf(call.invokeSuper(args)) + "/extension_demo"));
    }
}
