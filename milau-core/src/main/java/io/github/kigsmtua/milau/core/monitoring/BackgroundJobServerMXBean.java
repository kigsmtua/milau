package io.github.kigsmtua.milau.core.monitoring;

import java.util.List;

/**
 * One background job server over JMX. {@link MilauJmx} registers it.
 *
 * <p>It can pause and resume the server, both safe to undo. It cannot stop it: a closed server cannot
 * be started again, so stopping belongs to the application that owns the server.
 */
public interface BackgroundJobServerMXBean {

    /**
     * Returns the server's unique id, the owner of the leases it holds.
     *
     * @return the id
     */
    String getId();

    /**
     * Returns the server's name.
     *
     * @return the name
     */
    String getName();

    /**
     * Returns the queues the server claims from.
     *
     * @return the queue names
     */
    List<String> getQueues();

    /**
     * Returns where the server is in its life.
     *
     * @return the name of a {@link io.github.kigsmtua.milau.core.server.ServerState}
     */
    String getState();

    /**
     * Tells whether the server is paused.
     *
     * @return {@code true} while it claims no jobs because it was paused
     */
    boolean isPaused();

    /**
     * Tells whether the server is the master.
     *
     * @return {@code true} if it held the master lease at its latest heartbeat
     */
    boolean isMaster();

    /**
     * Returns how many jobs the server runs at once at most.
     *
     * @return the number of workers
     */
    int getWorkerCount();

    /**
     * Returns how many jobs the server is running now.
     *
     * @return the number of running jobs
     */
    int getRunningJobCount();

    /**
     * Returns how many jobs the server has completed since it was created.
     *
     * @return the number of SUCCEEDED outcomes stored
     */
    long getSucceededCount();

    /**
     * Returns how many failed attempts the server has scheduled a retry for since it was created.
     *
     * @return the number of retries stored
     */
    long getRetriedCount();

    /**
     * Returns how many jobs the server has moved to FAILED since it was created.
     *
     * @return the number of FAILED outcomes stored
     */
    long getFailedCount();

    /** Stops claiming jobs until {@link #resume()}; running jobs go on. */
    void pause();

    /** Claims jobs again after {@link #pause()}. */
    void resume();
}
