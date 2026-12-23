package io.github.kigsmtua.milau.core.client;

/**
 * Does the work for one {@link JobRequest} type. Register it in a {@link JobHandlerRegistry} so a
 * worker can find it from a job's type.
 *
 * <pre>{@code
 * final class SendWelcomeEmailHandler implements JobHandler<SendWelcomeEmail> {
 *     public void handle(SendWelcomeEmail request, JobContext context) {
 *         mailer.sendWelcome(request.userId());
 *     }
 * }
 * }</pre>
 *
 * @param <R> the request type
 */
@FunctionalInterface
public interface JobHandler<R extends JobRequest> {

    /**
     * Runs the job. Returning normally marks the attempt successful; throwing marks it failed.
     *
     * @param request the job's arguments
     * @param context facts about the job and this attempt, its log and its progress
     * @throws Exception if the attempt failed
     */
    void handle(R request, JobContext context) throws Exception;
}
