package io.github.kigsmtua.milau.core.server;

import io.github.kigsmtua.milau.core.job.Job;

/**
 * Hooks around every job a {@link BackgroundJobServer} runs: logging, metrics, tracing, or a retry
 * policy of your own. Every method has a default that does nothing, so implement only what you need.
 *
 * <p>Filters run on the job's worker thread, in the order they were added to the server, with the
 * job's {@link io.github.kigsmtua.milau.core.client.JobContext} bound as
 * {@link io.github.kigsmtua.milau.core.client.JobContext#current()} for {@link #beforeRun} and
 * {@link #afterRun}. Implementations must be thread-safe: the server runs many jobs at once.
 */
public interface JobFilter {

    /**
     * Runs before the job's handler. Throwing fails the attempt without running the handler, as if
     * the handler had thrown.
     *
     * @param job the job about to run, in PROCESSING
     * @throws Exception to fail the attempt
     */
    default void beforeRun(Job job) throws Exception {
    }

    /**
     * Runs after the job's handler returned or threw, before the outcome is stored. An exception
     * thrown here is logged and does not change the outcome.
     *
     * @param job the job that ran
     * @param failure what the handler or a {@link #beforeRun} threw, or {@code null} if the attempt
     *     succeeded
     */
    default void afterRun(Job job, Throwable failure) {
    }

    /**
     * Decides what a failed attempt leads to. The server starts from {@link FailureDecision#fail()}
     * and passes each filter's answer to the next; the last answer is applied. An exception thrown
     * here is logged and leaves the decision as it was.
     *
     * @param job the job whose attempt failed; {@link Job#attempt()} is that attempt's number
     * @param failure what the handler or a {@link #beforeRun} threw
     * @param decision the decision so far
     * @return the decision to pass on; return {@code decision} to leave it unchanged
     */
    default FailureDecision onFailure(Job job, Throwable failure, FailureDecision decision) {
        return decision;
    }
}
