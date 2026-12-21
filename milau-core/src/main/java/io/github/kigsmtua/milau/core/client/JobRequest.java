package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import java.util.Objects;

/**
 * The arguments of one unit of work. Implement it with a {@code record} annotated with
 * {@link JobType}; its components become the job's JSON {@code args}.
 *
 * <pre>{@code
 * @JobType("email.send-welcome")
 * record SendWelcomeEmail(long userId) implements JobRequest {}
 * }</pre>
 *
 * <p>A {@link JobHandler} for the same request class does the work.
 */
public interface JobRequest {

    /**
     * Returns the job type declared by a request class's {@link JobType} annotation.
     *
     * @param requestType the request class
     * @return its job type
     * @throws IllegalArgumentException if the class has no {@link JobType} annotation, or the type
     *     is invalid or the one reserved for lambda jobs, {@value MethodCall#JOB_TYPE}
     */
    static String typeOf(Class<? extends JobRequest> requestType) {
        Objects.requireNonNull(requestType, "requestType");
        JobType jobType = requestType.getAnnotation(JobType.class);
        if (jobType == null) {
            throw new IllegalArgumentException(
                    requestType.getName() + " must be annotated with @" + JobType.class.getSimpleName());
        }
        String type = JobConstraints.requireType(jobType.value());
        if (type.equals(MethodCall.JOB_TYPE)) {
            throw new IllegalArgumentException(requestType.getName() + " uses the job type " + type
                    + ", which is reserved for lambda jobs");
        }
        return type;
    }
}
