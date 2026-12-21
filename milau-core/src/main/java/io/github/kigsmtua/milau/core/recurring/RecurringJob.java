package io.github.kigsmtua.milau.core.recurring;

import io.github.kigsmtua.milau.core.schedule.Schedule;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * A stored recurring job: its {@link RecurringJobDefinition} and the scheduler's bookkeeping.
 * Immutable.
 *
 * <p>Storage providers build and change it only with {@link #create}, {@link #update},
 * {@link #withNextRunAt} and {@link #withVersion}, so every provider applies the same rules: an
 * unchanged definition changes nothing, and a changed schedule moves the next run to the new
 * schedule's first slot after the update.
 *
 * @param definition what runs and when
 * @param nextRunAt the next slot the scheduler has not yet made a run for
 * @param createdAt when the recurring job was first stored
 * @param updatedAt when its definition last changed
 * @param version the storage version: {@code 0} for a recurring job never stored, then one higher on
 *     every write
 */
public record RecurringJob(
        RecurringJobDefinition definition, Instant nextRunAt, Instant createdAt, Instant updatedAt, long version) {

    /** Requires every field and keeps times to the microsecond, as jobs do. */
    public RecurringJob {
        Objects.requireNonNull(definition, "definition");
        nextRunAt = micros(nextRunAt, "nextRunAt");
        createdAt = micros(createdAt, "createdAt");
        updatedAt = micros(updatedAt, "updatedAt");
        if (version < 0) {
            throw new IllegalArgumentException("version must not be negative: " + version);
        }
    }

    /**
     * Makes a new recurring job, due at its schedule's first slot after {@code now}.
     *
     * @param definition what runs and when
     * @param now the time of creation
     * @return an unsaved recurring job at version 0
     */
    public static RecurringJob create(RecurringJobDefinition definition, Instant now) {
        Objects.requireNonNull(definition, "definition");
        Instant created = micros(now, "now");
        return new RecurringJob(definition, definition.schedule().nextAfter(created), created, created, 0);
    }

    /**
     * Applies a new definition with the same id. An equal definition changes nothing, so registering
     * the same recurring job again is idempotent. A changed schedule moves the next run to the new
     * schedule's first slot after {@code now}; any other change keeps it.
     *
     * @param newDefinition the definition to store
     * @param now the time of the update
     * @return this recurring job if nothing changed, otherwise the updated one at the same version
     * @throws IllegalArgumentException if the new definition has another id
     */
    public RecurringJob update(RecurringJobDefinition newDefinition, Instant now) {
        Objects.requireNonNull(newDefinition, "newDefinition");
        if (!newDefinition.id().equals(id())) {
            throw new IllegalArgumentException(
                    "recurring job " + id() + " cannot be updated with the definition of " + newDefinition.id());
        }
        if (newDefinition.equals(definition)) {
            return this;
        }
        Instant updated = micros(now, "now");
        Instant next = newDefinition.schedule().equals(definition.schedule())
                ? nextRunAt
                : newDefinition.schedule().nextAfter(updated);
        return new RecurringJob(newDefinition, next, createdAt, updated, version);
    }

    /**
     * Returns this recurring job with another next run, as the scheduler stores it.
     *
     * @param newNextRunAt the next slot without a run
     * @return the changed recurring job at the same version
     */
    public RecurringJob withNextRunAt(Instant newNextRunAt) {
        return new RecurringJob(definition, newNextRunAt, createdAt, updatedAt, version);
    }

    /**
     * Returns this recurring job at another storage version. Only storage providers call this.
     *
     * @param newVersion the version it is stored at
     * @return the same recurring job at {@code newVersion}
     */
    public RecurringJob withVersion(long newVersion) {
        return new RecurringJob(definition, nextRunAt, createdAt, updatedAt, newVersion);
    }

    /**
     * Returns the recurring job's id.
     *
     * @return the id
     */
    public String id() {
        return definition.id();
    }

    /**
     * Returns when the recurring job runs.
     *
     * @return the schedule
     */
    public Schedule schedule() {
        return definition.schedule();
    }

    private static Instant micros(Instant instant, String name) {
        return Objects.requireNonNull(instant, name).truncatedTo(ChronoUnit.MICROS);
    }
}
