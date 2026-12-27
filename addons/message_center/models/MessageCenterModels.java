package jodoo.addons.message_center.models;

import jodoo.core.meta.Method;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.ModelDef;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Compiled Java entry point for the {@code message_center} addon. */
public final class MessageCenterModels implements AddonCode {
    @Override
    public String addon() { return "message_center"; }

    @Override
    public List<ModelSpec> models() {
        List<ModelSpec> out = new ArrayList<>();
        for (ModelDef d : MessageCenterDefs.defs())
            out.add(new ModelSpec(d.name, d.recName, List.copyOf(d.fields), d.abstractModel));
        return out;
    }

    @Override
    public List<ExtensionSpec> extensions() {
        return List.of(new ExtensionSpec(MessageCenterDefs.MESSAGE,
                MessageCenterDefs.extensionFields()));
    }

    @Override
    public List<MethodSpec> methods() {
        List<MethodSpec> out = new ArrayList<>();
        out.add(new MethodSpec(MessageCenterDefs.MESSAGE, "open_message", (c, a) ->
                MessageCenterService.open(Env.of(c.env), firstId(c.ids))));
        out.add(new MethodSpec(MessageCenterDefs.MESSAGE, "set_access_scope", (c, a) ->
                MessageCenterService.setAccessScope(Env.of(c.env), firstId(c.ids), strArg(a, 0))));
        out.add(new MethodSpec(MessageCenterDefs.MESSAGE, "assign_unit", (c, a) ->
                MessageCenterService.assignUnit(Env.of(c.env), firstId(c.ids), intArg(a, 0))));
        out.add(new MethodSpec(MessageCenterDefs.MESSAGE, "assign_owner", (c, a) ->
                MessageCenterService.assignOwner(Env.of(c.env), firstId(c.ids), intArg(a, 0))));
        out.add(new MethodSpec(MessageCenterDefs.MESSAGE, "grant_access", (c, a) ->
                MessageCenterService.grantAccess(Env.of(c.env), firstId(c.ids),
                        intArg(a, 0), intArg(a, 1), strArg(a, 2))));
        out.add(new MethodSpec(MessageCenterDefs.ACCESS, "action_revoke", (c, a) ->
                MessageCenterService.revokeAccess(Env.of(c.env), firstId(c.ids))));
        out.add(new MethodSpec(MessageCenterDefs.MESSAGE, "center_list", (c, a) ->
                MessageCenterService.list(Env.of(c.env), strArg(a, 0), strArg(a, 1),
                        intArg(a, 2)), MethodKind.MODEL));
        return out;
    }

    private static int firstId(List<Integer> ids) {
        return ids == null || ids.isEmpty() ? 0 : ids.get(0);
    }

    private static int intArg(Object[] args, int index) {
        Object value = args != null && args.length > index ? args[index] : null;
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static String strArg(Object[] args, int index) {
        Object value = args != null && args.length > index ? args[index] : null;
        return value == null ? null : String.valueOf(value);
    }
}
