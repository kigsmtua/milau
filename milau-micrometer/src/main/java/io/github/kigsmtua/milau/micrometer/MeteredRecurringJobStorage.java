package io.github.kigsmtua.milau.micrometer;

import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.storage.Page;
import io.github.kigsmtua.milau.core.storage.PageRequest;
import io.github.kigsmtua.milau.core.storage.RecurringJobStorage;
import io.github.kigsmtua.milau.core.storage.RecurringRun;
import io.github.kigsmtua.milau.core.storage.ScheduledRuns;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** A {@link MeteredJobStorage} of a storage that keeps recurring jobs too. */
final class MeteredRecurringJobStorage extends MeteredJobStorage<RecurringJobStorage> implements RecurringJobStorage {

    MeteredRecurringJobStorage(RecurringJobStorage delegate, MilauMetrics metrics) {
        super(delegate, metrics);
    }

    @Override
    public RecurringJob saveRecurringJob(RecurringJobDefinition definition) {
        return timed("saveRecurringJob", () -> delegate.saveRecurringJob(definition));
    }

    @Override
    public Optional<RecurringJob> findRecurringJob(String id) {
        return timed("findRecurringJob", () -> delegate.findRecurringJob(id));
    }

    @Override
    public Page<RecurringJob> findRecurringJobs(PageRequest page) {
        return timed("findRecurringJobs", () -> delegate.findRecurringJobs(page));
    }

    @Override
    public List<RecurringJob> findDueRecurringJobs(Instant dueBy, int limit) {
        return timed("findDueRecurringJobs", () -> delegate.findDueRecurringJobs(dueBy, limit));
    }

    @Override
    public ScheduledRuns scheduleRecurringRuns(
            RecurringJob recurringJob, List<RecurringRun> runs, Instant nextRunAt) {
        ScheduledRuns stored = timed("scheduleRecurringRuns",
                () -> delegate.scheduleRecurringRuns(recurringJob, runs, nextRunAt));
        metrics.record(m -> stored.created().forEach(m::enqueued));
        return stored;
    }

    @Override
    public boolean deleteRecurringJob(String id) {
        return timed("deleteRecurringJob", () -> delegate.deleteRecurringJob(id));
    }
}
