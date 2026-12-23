package jodoo.core.worker;

import jodoo.core.orm.Env;

/** In-process handler for a durable job kind; returns a result string on success. */
@FunctionalInterface
public interface JobHandler {
    String run(Env env, JobQueue.Job job) throws Exception;
}
