package jodoo.core.worker;

import jodoo.core.runtime.WorkerRole;

import java.util.Map;

/**
 * Common control surface for a single {@link Worker} and a {@link WorkerPool}.
 * Both share one {@link JobQueue}, so state transitions and lease fencing remain
 * identical regardless of how many runner instances are active.
 */
public interface WorkerControl extends WorkerRole {
    @Override default String kind() { return CRON; }
    JobQueue queue();
    void start();
    void startPaused();
    void pause();
    void resume();
    void stop();
    void tick();
    WorkerControl register(String kind, JobHandler handler);
    Map<String, Object> stats();
}
