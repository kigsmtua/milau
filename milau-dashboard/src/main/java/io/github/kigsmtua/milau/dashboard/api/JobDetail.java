package io.github.kigsmtua.milau.dashboard.api;

import java.util.List;
import java.util.Map;

/**
 * Everything about one job.
 *
 * @param job the job as a list shows it
 * @param args the handler's arguments, as JSON
 * @param metadata the job's metadata
 * @param version the job's storage version
 * @param leaseExpiresAt when a PROCESSING job's lease runs out, otherwise {@code null}
 * @param progress how far the job's latest run has got, or {@code null} if it reported nothing or the job
 *     waits to run
 * @param history every state the job has been in, oldest first
 * @param canRequeue whether {@link DashboardApi#requeue} would accept the job in its current state
 * @param canDelete whether {@link DashboardApi#delete} would accept the job in its current state
 */
public record JobDetail(
        JobSummary job,
        Object args,
        Map<String, String> metadata,
        long version,
        String leaseExpiresAt,
        ProgressView progress,
        List<HistoryEntry> history,
        boolean canRequeue,
        boolean canDelete) {
}
