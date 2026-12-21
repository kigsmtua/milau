package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.context.SmartLifecycle;

/**
 * Ties the background job server to the application context: it starts once every bean is ready,
 * so jobs never run against a half-built context, and stops when the context closes, before any bean
 * is destroyed. Before starting the server it gives it the recurring jobs the beans declare, which
 * can be found only once every singleton exists.
 *
 * <p>Stopping is the server's graceful shutdown: it stops claiming, lets running jobs finish for up
 * to {@code milau.background-job-server.shutdown-timeout}, then interrupts the rest and hands them
 * back to storage. It runs on a virtual thread of its own, in the same lifecycle phase as the web
 * server's graceful shutdown, so in-flight requests and running jobs drain together. Spring waits for
 * the phase up to {@code spring.lifecycle.timeout-per-shutdown-phase}; if that runs out first, the
 * server's destroy method waits for the shutdown to finish before storage is closed.
 *
 * <p>Stopping closes the server for good: it cannot be started again, so a context that is stopped
 * and then started again (or a CRaC checkpoint and restore) is not supported.
 */
final class MilauServerLifecycle implements SmartLifecycle {

    /** The phase of Spring Boot's web server graceful shutdown. */
    static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 1024;

    private final BackgroundJobServer server;
    private final Supplier<List<RecurringJobDefinition>> recurringJobs;
    private volatile boolean running;

    MilauServerLifecycle(BackgroundJobServer server, Supplier<List<RecurringJobDefinition>> recurringJobs) {
        this.server = Objects.requireNonNull(server, "server");
        this.recurringJobs = Objects.requireNonNull(recurringJobs, "recurringJobs");
    }

    @Override
    public void start() {
        server.addRecurringJobs(recurringJobs.get());
        server.start();
        running = true;
    }

    @Override
    public void stop() {
        try {
            server.close();
        } finally {
            running = false;
        }
    }

    @Override
    public void stop(Runnable callback) {
        Thread.ofVirtual().name("milau-server-shutdown").start(() -> {
            try {
                stop();
            } finally {
                callback.run();
            }
        });
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }
}
