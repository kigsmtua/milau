package io.github.kigsmtua.milau.micrometer;

import io.github.kigsmtua.milau.core.job.Job;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter.MeterProvider;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Locale;

/** The counters and timers Milau records in one registry. Each meter appears on its first event. */
final class Meters {

    private final MeterProvider<Counter> enqueued;
    private final MeterProvider<Counter> succeeded;
    private final MeterProvider<Counter> retried;
    private final MeterProvider<Counter> failed;
    private final MeterProvider<Timer> processing;
    private final MeterProvider<Timer> queueLatency;
    private final MeterProvider<Timer> storageOperations;

    Meters(MeterRegistry registry) {
        this.enqueued = jobCounter(registry, "milau.jobs.enqueued", "Jobs created through this application's storage");
        this.succeeded = jobCounter(registry, "milau.jobs.succeeded", "Jobs this application completed");
        this.retried = jobCounter(registry, "milau.jobs.retried", "Failed attempts scheduled for a retry");
        this.failed = jobCounter(registry, "milau.jobs.failed", "Jobs that failed with no retry left");
        this.processing = Timer.builder("milau.jobs.processing")
                .description("Time this application's background job server took to run a job")
                .withRegistry(registry);
        this.queueLatency = Timer.builder("milau.jobs.queue.latency")
                .description("Time between a job becoming ready to run and a server claiming it")
                .withRegistry(registry);
        this.storageOperations = Timer.builder("milau.storage.operations")
                .description("Time storage calls took")
                .withRegistry(registry);
    }

    private static MeterProvider<Counter> jobCounter(MeterRegistry registry, String name, String description) {
        return Counter.builder(name).description(description).withRegistry(registry);
    }

    void enqueued(Job job) {
        enqueued.withTags("queue", job.queue(), "type", job.type(),
                "state", job.state().name().toLowerCase(Locale.ROOT)).increment();
    }

    void succeeded(Job job) {
        succeeded.withTags("queue", job.queue(), "type", job.type()).increment();
    }

    void retried(Job job) {
        retried.withTags("queue", job.queue(), "type", job.type()).increment();
    }

    void failed(Job job) {
        failed.withTags("queue", job.queue(), "type", job.type()).increment();
    }

    void processed(Job job, boolean success, Duration time) {
        processing.withTags("queue", job.queue(), "type", job.type(), "outcome", success ? "success" : "failure")
                .record(time);
    }

    void waited(Job job, Duration time) {
        queueLatency.withTags("queue", job.queue(), "type", job.type()).record(time);
    }

    void storageCall(String operation, String outcome, Duration time) {
        storageOperations.withTags("operation", operation, "outcome", outcome).record(time);
    }
}
