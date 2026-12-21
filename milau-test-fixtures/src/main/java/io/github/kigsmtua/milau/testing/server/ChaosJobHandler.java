package io.github.kigsmtua.milau.testing.server;

import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobHandler;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Runs a {@link ChaosJob} on one server: it works in short slices, recording the start, every slice
 * and the end in an {@link ExecutionJournal}, and stops at once when interrupted.
 *
 * <p>To simulate a server killed inside one JVM, give it a {@code killed} condition: once it holds,
 * the handler freezes, recording nothing more and ignoring interrupts, as a dead process would,
 * until {@link #thaw()}.
 */
public final class ChaosJobHandler implements JobHandler<ChaosJob> {

    private static final Duration SLICE = Duration.ofMillis(25);

    private final ExecutionJournal journal;
    private final String server;
    private final BooleanSupplier killed;
    private volatile boolean thawed;

    /**
     * Creates a handler for one server.
     *
     * @param journal where the job's attempts are recorded
     * @param server the name of the server it runs on
     * @param killed whether the server has been killed; {@code () -> false} for a real process
     */
    public ChaosJobHandler(ExecutionJournal journal, String server, BooleanSupplier killed) {
        this.journal = Objects.requireNonNull(journal, "journal");
        this.server = Objects.requireNonNull(server, "server");
        this.killed = Objects.requireNonNull(killed, "killed");
    }

    @Override
    public void handle(ChaosJob request, JobContext context) throws InterruptedException {
        freezeIfKilled();
        journal.started(context, server);
        long end = System.nanoTime() + Duration.ofMillis(request.millis()).toNanos();
        try {
            long remaining;
            while ((remaining = end - System.nanoTime()) > 0) {
                Thread.sleep(Duration.ofNanos(Math.min(remaining, SLICE.toNanos())));
                freezeIfKilled();
                journal.alive(context, server);
            }
        } catch (InterruptedException e) {
            freezeIfKilled();
            journal.ended(context, server, "interrupted");
            throw e;
        }
        journal.ended(context, server, "ok");
    }

    /** Lets frozen handlers return, without recording anything, so their threads end. */
    public void thaw() {
        thawed = true;
    }

    private void freezeIfKilled() throws InterruptedException {
        if (!killed.getAsBoolean()) {
            return;
        }
        while (!thawed) {
            // A dead process ignores interrupts: drop them, so parking does not return at once.
            Thread.interrupted();
            LockSupport.parkNanos(this, SLICE.toNanos());
        }
        throw new InterruptedException("the server was killed");
    }
}
