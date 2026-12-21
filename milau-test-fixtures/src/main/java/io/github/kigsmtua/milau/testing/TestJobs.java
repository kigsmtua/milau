package io.github.kigsmtua.milau.testing;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Makes new, unsaved jobs for tests. */
public final class TestJobs {

    /** The job type of every test job. */
    public static final String TYPE = "milau.test-job";

    private TestJobs() {
    }

    /**
     * Makes a descriptor stamped with {@code clock}'s time.
     *
     * @param queue the queue
     * @param clock the clock for the id and creation time
     * @return a descriptor with fixed args, a label, metadata and three retries
     */
    public static JobDescriptor descriptor(String queue, Clock clock) {
        return new JobDescriptor(
                JobId.newId(clock),
                TYPE,
                queue,
                "test job",
                "{\"answer\":42}",
                List.of("test"),
                Map.of("origin", "milau-test-fixtures"),
                3,
                clock.instant());
    }

    /**
     * Makes a new ENQUEUED job.
     *
     * @param queue the queue
     * @param clock the clock for the id and creation time
     * @return an unsaved job at version 0
     */
    public static Job enqueued(String queue, Clock clock) {
        return Job.enqueued(descriptor(queue, clock));
    }

    /**
     * Makes a new SCHEDULED job.
     *
     * @param queue the queue
     * @param clock the clock for the id and creation time
     * @param scheduledAt when the job becomes claimable
     * @return an unsaved job at version 0
     */
    public static Job scheduled(String queue, Clock clock, Instant scheduledAt) {
        return Job.scheduled(descriptor(queue, clock), scheduledAt);
    }
}
