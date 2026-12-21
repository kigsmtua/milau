package io.github.kigsmtua.milau.testing.server;

import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.job.JobId;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A record, in a file, of when each job attempt ran: for chaos tests that kill servers and must then
 * prove no job ran on two servers at once.
 *
 * <p>Each event is appended to the file with a write of its own, so the events of a process killed
 * with {@code kill -9} are kept up to its last one. Several processes write files of their own, and
 * {@link #read} merges them. Times come from the system clock, which every process on one machine
 * shares. Thread-safe.
 */
public final class ExecutionJournal implements AutoCloseable {

    private static final String STARTED = "started";
    private static final String ALIVE = "alive";
    private static final String ENDED = "ended";

    /**
     * Not a {@link java.nio.channels.FileChannel}: interrupting a thread that writes to one closes the
     * channel, and handlers are interrupted on purpose.
     */
    private final FileOutputStream out;
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * Opens a journal, creating the file or appending to it.
     *
     * @param file the journal file
     * @throws IOException if the file cannot be opened
     */
    public ExecutionJournal(Path file) throws IOException {
        this.out = new FileOutputStream(file.toFile(), true);
    }

    /**
     * Records that an attempt started.
     *
     * @param job the job's context
     * @param server the server running it
     */
    public void started(JobContext job, String server) {
        write(STARTED, job, server, "");
    }

    /**
     * Records that an attempt is still running.
     *
     * @param job the job's context
     * @param server the server running it
     */
    public void alive(JobContext job, String server) {
        write(ALIVE, job, server, "");
    }

    /**
     * Records that an attempt ended.
     *
     * @param job the job's context
     * @param server the server running it
     * @param outcome how it ended, such as {@code ok} or {@code interrupted}
     */
    public void ended(JobContext job, String server, String outcome) {
        write(ENDED, job, server, outcome);
    }

    @Override
    public void close() throws IOException {
        out.close();
    }

    private void write(String event, JobContext job, String server, String outcome) {
        String line = String.join("\t", event, job.jobId().toString(), Integer.toString(job.attempt()),
                server, Instant.now().toString(), outcome) + "\n";
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        lock.lock();
        try {
            out.write(bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * One attempt of a job, as the journals recorded it.
     *
     * @param jobId the job
     * @param attempt the attempt
     * @param server the server that ran it
     * @param start when it started
     * @param lastSeen its last recorded event: when it ended or, if it never did (its process was
     *     killed), when it was last seen running
     * @param outcome how it ended, or {@code null} if no end was recorded
     */
    public record Execution(JobId jobId, int attempt, String server, Instant start, Instant lastSeen, String outcome) {

        /** Requires every field but the outcome. */
        public Execution {
            Objects.requireNonNull(jobId, "jobId");
            Objects.requireNonNull(server, "server");
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(lastSeen, "lastSeen");
        }
    }

    /**
     * Reads journal files into executions, ordered by start time.
     *
     * @param files the journal files of every process
     * @return every attempt the journals recorded
     * @throws IOException if a file cannot be read
     */
    public static List<Execution> read(Collection<Path> files) throws IOException {
        Map<String, Execution> executions = new LinkedHashMap<>();
        for (Path file : files) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] fields = line.split("\t", -1);
                if (fields.length != 6) {
                    // A process killed in the middle of a write can leave its last line incomplete.
                    continue;
                }
                var jobId = JobId.parse(fields[1]);
                int attempt = Integer.parseInt(fields[2]);
                String server = fields[3];
                Instant at = Instant.parse(fields[4]);
                String key = fields[1] + "#" + attempt + "@" + server;
                Execution known = executions.get(key);
                Execution updated = switch (fields[0]) {
                    case STARTED -> new Execution(jobId, attempt, server, at, at, null);
                    case ALIVE -> known == null ? null : new Execution(jobId, attempt, server, known.start(),
                            max(known.lastSeen(), at), known.outcome());
                    case ENDED -> known == null ? null : new Execution(jobId, attempt, server, known.start(),
                            max(known.lastSeen(), at), fields[5]);
                    default -> throw new IllegalStateException("unknown journal event in " + file + ": " + line);
                };
                if (updated != null) {
                    executions.put(key, updated);
                }
            }
        }
        return executions.values().stream().sorted(Comparator.comparing(Execution::start)).toList();
    }

    /**
     * Finds every pair of attempts of one job that ran at the same time.
     *
     * @param executions the executions, as {@link #read} returns them
     * @return a description of each overlap; empty if no job ever ran twice at once
     */
    public static List<String> overlaps(List<Execution> executions) {
        Map<JobId, List<Execution>> byJob = new LinkedHashMap<>();
        for (Execution execution : executions) {
            byJob.computeIfAbsent(execution.jobId(), id -> new ArrayList<>()).add(execution);
        }
        var overlaps = new ArrayList<String>();
        for (List<Execution> attempts : byJob.values()) {
            attempts.sort(Comparator.comparing(Execution::start));
            Execution latest = null;
            for (Execution attempt : attempts) {
                if (latest != null && attempt.start().isBefore(latest.lastSeen())) {
                    overlaps.add(attempt + " started before " + latest + " was last seen");
                }
                if (latest == null || attempt.lastSeen().isAfter(latest.lastSeen())) {
                    latest = attempt;
                }
            }
        }
        return overlaps;
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }
}
