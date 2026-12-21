package io.github.kigsmtua.milau.core.client;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Maps job types to the request class and {@link JobHandler} that run them. Immutable once built.
 *
 * <pre>{@code
 * JobHandlerRegistry registry = JobHandlerRegistry.builder()
 *         .register(SendWelcomeEmail.class, new SendWelcomeEmailHandler(mailer))
 *         .build();
 * }</pre>
 */
public final class JobHandlerRegistry {

    private final Map<String, Registration<?>> registrations;

    private JobHandlerRegistry(Map<String, Registration<?>> registrations) {
        this.registrations = Map.copyOf(registrations);
    }

    /**
     * Starts an empty registry.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Finds the registration for a job type.
     *
     * @param type the job type
     * @return the registration, or empty if no handler is registered for the type
     */
    public Optional<Registration<?>> find(String type) {
        return Optional.ofNullable(registrations.get(Objects.requireNonNull(type, "type")));
    }

    /**
     * Returns every registered job type.
     *
     * @return an unmodifiable set
     */
    public Set<String> types() {
        return registrations.keySet();
    }

    /**
     * A job type with its request class and handler.
     *
     * @param <R> the request type
     * @param type the job type
     * @param requestType the request class the job's args are read into
     * @param handler the handler that runs the job
     */
    public record Registration<R extends JobRequest>(
            String type, Class<R> requestType, JobHandler<? super R> handler) {

        /** Requires every field. */
        public Registration {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(requestType, "requestType");
            Objects.requireNonNull(handler, "handler");
        }

        /**
         * Reads the job's args into the request class and runs the handler, with the job's
         * {@link JobContext} bound as {@link JobContext#current()}.
         *
         * @param job the job to run, of this registration's type
         * @param jsonMapper reads the args
         * @throws Exception whatever the handler throws
         */
        public void run(Job job, JsonMapper jsonMapper) throws Exception {
            if (!type.equals(job.type())) {
                throw new IllegalArgumentException(
                        "job " + job.id() + " has type " + job.type() + ", not " + type);
            }
            R request = jsonMapper.fromJson(job.args(), requestType);
            JobContext context = JobContext.of(job);
            context.call(() -> {
                handler.handle(request, context);
                return null;
            });
        }
    }

    /** Builds a {@link JobHandlerRegistry}. Not thread-safe. */
    public static final class Builder {

        private final Map<String, Registration<?>> registrations = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * Registers the handler for a request class, under the class's {@link JobType}.
         *
         * @param <R> the request type
         * @param requestType the request class
         * @param handler the handler
         * @return this builder
         * @throws IllegalArgumentException if the class has no valid {@link JobType}, or its type is
         *     already registered
         */
        public <R extends JobRequest> Builder register(
                Class<R> requestType, JobHandler<? super R> handler) {
            String type = JobRequest.typeOf(requestType);
            var registration = new Registration<>(type, requestType, handler);
            Registration<?> previous = registrations.putIfAbsent(type, registration);
            if (previous != null) {
                throw new IllegalArgumentException("job type " + type + " is already registered for "
                        + previous.requestType().getName());
            }
            return this;
        }

        /**
         * Builds the registry.
         *
         * @return an immutable registry of everything registered so far
         */
        public JobHandlerRegistry build() {
            return new JobHandlerRegistry(registrations);
        }
    }
}
