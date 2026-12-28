package io.github.kigsmtua.milau.core.monitoring;

/**
 * What is in a storage, over JMX, from every server that uses it. {@link MilauJmx} registers it.
 *
 * <p>Reading an attribute never waits for storage: the counts are those of the latest
 * {@link StorageCounts} read. Every attribute is {@code -1} until the first read has finished.
 */
public interface JobStorageMXBean {

    /**
     * Returns how many jobs are SCHEDULED.
     *
     * @return the count
     */
    long getScheduledJobs();

    /**
     * Returns how many jobs are ENQUEUED.
     *
     * @return the count
     */
    long getEnqueuedJobs();

    /**
     * Returns how many jobs are PROCESSING.
     *
     * @return the count
     */
    long getProcessingJobs();

    /**
     * Returns how many jobs are SUCCEEDED.
     *
     * @return the count
     */
    long getSucceededJobs();

    /**
     * Returns how many jobs are FAILED.
     *
     * @return the count
     */
    long getFailedJobs();

    /**
     * Returns how many jobs are DELETED.
     *
     * @return the count
     */
    long getDeletedJobs();

    /**
     * Returns how many background job servers are registered.
     *
     * @return the count
     */
    long getServers();
}
