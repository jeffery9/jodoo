package jodoo.core.worker;

import jodoo.core.runtime.Json;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** {@code /admin} actions for worker inspection, enqueueing and lifecycle control. */
public final class WorkerAdmin {
    private static final List<String> ACTIONS = List.of(
            "worker_stats", "worker_enqueue", "worker_job", "worker_pause", "worker_resume",
            "worker_tick", "worker_roles");

    private final WorkerControl worker;

    public WorkerAdmin(WorkerControl worker) {
        if (worker == null) throw new IllegalArgumentException("worker is required");
        this.worker = worker;
    }

    public boolean supports(String action) { return ACTIONS.contains(action); }

    public Map<String, Object> handle(String action, Map<String, Object> req) throws Exception {
        return switch (action) {
            case "worker_roles" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("roles", List.of(worker.kind()));
                out.put(worker.kind(), worker.stats());
                yield out;
            }
            case "worker_stats" -> stats();
            case "worker_enqueue" -> {
                Object kind = req.get("kind");
                if (!(kind instanceof String s) || s.isBlank())
                    throw new IllegalArgumentException("worker_enqueue requires kind");
                Object payload = req.get("payload");
                Map<String, Object> vals = payload instanceof Map<?, ?> m
                        ? Json.object(Json.stringify(m)) : Map.of();
                int id = worker.queue().enqueue(worker.queue().env(), s,
                        req.get("name") == null ? null : String.valueOf(req.get("name")),
                        vals, intOrNull(req.get("max_attempts")), intOrNull(req.get("sequence")),
                        req.get("singleton_key") == null ? null : String.valueOf(req.get("singleton_key")),
                        null, System.currentTimeMillis());
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("id", id);
                out.put("state", "ready");
                yield out;
            }
            case "worker_job" -> {
                JobQueue.Job job = worker.queue().get(worker.queue().env(),
                        ((Number) req.get("id")).intValue());
                if (job == null) throw new IllegalArgumentException("unknown job");
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("id", job.id());
                out.put("kind", job.kind());
                out.put("state", job.state());
                out.put("attempts", job.attempts());
                out.put("result", job.result());
                out.put("error", job.error());
                yield out;
            }
            case "worker_pause" -> { worker.pause(); yield stats(); }
            case "worker_resume" -> { worker.resume(); yield stats(); }
            case "worker_tick" -> { worker.tick(); yield stats(); }
            default -> throw new IllegalArgumentException("unknown worker admin action: " + action);
        };
    }

    private Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("worker", worker.stats());
        return out;
    }

    private static Integer intOrNull(Object o) {
        return o instanceof Number n ? n.intValue() : null;
    }
}
