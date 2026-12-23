package jodoo.core.runtime;

import java.util.Map;

/**
 * Inspection contract shared by jodoo's two first-class worker roles:
 * {@value #HTTP} (concurrent HTTP request handling) and {@value #CRON}
 * (durable job queue and scheduled {@code ir.cron} execution).
 */
public interface WorkerRole {
    String HTTP = "http";
    String CRON = "cron";

    String kind();
    Map<String, Object> stats();
}
