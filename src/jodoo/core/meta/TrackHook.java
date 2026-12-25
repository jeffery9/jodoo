package jodoo.core.meta;

import java.util.Map;

/**
 * Generation-scoped hook invoked by {@code Env.write} after changed rows are
 * staged and before flush/commit, so generated effects share the transaction.
 * Declared in {@code meta} so the ORM never imports concrete addon services.
 */
public interface TrackHook {
    void onWrite(CallContext ctx, String model,
                 Map<Integer, Map<String, Object>> before,
                 Map<Integer, Map<String, Object>> after,
                 java.util.Set<String> changedFields) throws Exception;
}
