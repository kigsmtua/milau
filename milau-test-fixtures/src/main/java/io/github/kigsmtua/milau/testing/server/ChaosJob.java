package io.github.kigsmtua.milau.testing.server;

import io.github.kigsmtua.milau.core.client.JobRequest;
import io.github.kigsmtua.milau.core.client.JobType;

/**
 * A job for chaos tests: it runs for {@code millis} milliseconds, recording itself in an
 * {@link ExecutionJournal} as it goes.
 *
 * @param millis how long the job runs
 */
@JobType("milau.chaos")
public record ChaosJob(long millis) implements JobRequest {
}
