package jodoo.addons.project.actions;

import jodoo.core.module.AddonCode;
import jodoo.core.module.ServerActionSpec;
import jodoo.core.ir.ServerActionContext;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Compiled Java server action handlers for the {@code project} addon.
 *
 * <p>Referenced from {@code ir.actions.server} data rows by handler name, such as
 * {@code project.archive_done}. Installing the addon publishes these handlers in the
 * immutable Registry generation; uninstalling it withdraws them.</p>
 */
public final class ProjectServerActions implements AddonCode {
    @Override
    public String addon() { return "project"; }

    @Override
    public List<ServerActionSpec> serverActions() {
        return List.of(new ServerActionSpec("project.archive_done", this::archiveDone));
    }

    /** Archives active project.task records that are already in the done state. */
    private Object archiveDone(ServerActionContext ctx) throws Exception {
        Env env = ctx.env();
        if (!"project.task".equals(ctx.model())) return 0;
        List<Integer> done = new ArrayList<>();
        for (int id : ctx.ids()) {
            if ("done".equals(env.read("project.task", id, "state"))
                    && Boolean.TRUE.equals(env.read("project.task", id, "active")))
                done.add(id);
        }
        if (!done.isEmpty()) env.write("project.task", done, Map.of("active", false));
        return done.size();
    }
}
