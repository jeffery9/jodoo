package jodoo.addons.handoff_effect_demo.models;

import jodoo.core.meta.MethodKind;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/** Fixture methods with side effects inside and outside a handoff page grant. */
public final class HandoffEffectCode implements AddonCode {
    @Override public String addon() { return "handoff_effect_demo"; }

    @Override
    public List<MethodSpec> methods() {
        return List.of(
                new MethodSpec("res.partner", "handoff_rename", (call, args) -> {
                    String name = String.valueOf(args[0]);
                    call.write(Map.of("name", name));
                    return name;
                }, MethodKind.RECORD),
                new MethodSpec("res.partner", "handoff_touch_email", (call, args) -> {
                    String email = String.valueOf(args[0]);
                    call.write(Map.of("email", email));
                    return email;
                }, MethodKind.RECORD),
                new MethodSpec("res.partner", "handoff_rename_other", (call, args) -> {
                    int partnerId = ((Number) args[0]).intValue();
                    String name = String.valueOf(args[1]);
                    Env.of(call.env).write("res.partner", List.of(partnerId), Map.of("name", name));
                    return name;
                }, MethodKind.RECORD),
                new MethodSpec("res.partner", "handoff_touch_user", (call, args) -> {
                    int userId = ((Number) args[0]).intValue();
                    String name = String.valueOf(args[1]);
                    Env.of(call.env).write("res.users", List.of(userId), Map.of("name", name));
                    return name;
                }, MethodKind.RECORD),
                new MethodSpec("res.partner", "handoff_rename_then_touch_user", (call, args) -> {
                    String name = String.valueOf(args[0]);
                    int userId = ((Number) args[1]).intValue();
                    String userName = String.valueOf(args[2]);
                    call.write(Map.of("name", name));
                    Env.of(call.env).write("res.users", List.of(userId),
                            Map.of("name", userName));
                    return name;
                }, MethodKind.RECORD),
                new MethodSpec("res.partner", "handoff_unlink_partner", (call, args) -> {
                    int partnerId = ((Number) args[0]).intValue();
                    Env.of(call.env).unlink("res.partner", List.of(partnerId));
                    return true;
                }, MethodKind.RECORD),
                new MethodSpec("res.partner", "handoff_create_partner", (call, args) -> {
                    String name = String.valueOf(args[0]);
                    return Env.of(call.env).create("res.partner", Map.of("name", name));
                }, MethodKind.MODEL));
    }
}
