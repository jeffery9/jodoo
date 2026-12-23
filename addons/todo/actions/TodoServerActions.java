package jodoo.addons.todo.actions;

import jodoo.core.module.AddonCode;
import jodoo.core.module.ServerActionSpec;
import jodoo.core.ir.ServerActionContext;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Compiled Java server action handlers for the {@code todo} addon.
 *
 * <p>Referenced from {@code ir.actions.server} data rows by handler name, such as
 * {@code todo.archive_done}. Installing the addon publishes these handlers in the
 * immutable Registry generation; uninstalling it withdraws them.</p>
 */
public final class TodoServerActions implements AddonCode {
    @Override
    public String addon() { return "todo"; }

    @Override
    public List<ServerActionSpec> serverActions() {
        return List.of(new ServerActionSpec("todo.archive_done", this::archiveDone));
    }

    /** Archives active todo.task records that are already in the done state. */
    private Object archiveDone(ServerActionContext ctx) throws Exception {
        Env env = ctx.env();
        if (!"todo.task".equals(ctx.model())) return 0;
        List<Integer> done = new ArrayList<>();
        for (int id : ctx.ids()) {
            if ("done".equals(env.read("todo.task", id, "state"))
                    && Boolean.TRUE.equals(env.read("todo.task", id, "active")))
                done.add(id);
        }
        if (!done.isEmpty()) env.write("todo.task", done, Map.of("active", false));
        return done.size();
    }
}
