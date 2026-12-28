package io.github.kigsmtua.milau.core.monitoring;

import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.management.InstanceNotFoundException;
import javax.management.JMException;
import javax.management.MBeanServer;
import javax.management.MalformedObjectNameException;
import javax.management.ObjectName;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Registers Milau's MBeans, and unregisters them when it is closed.
 *
 * <pre>{@code
 * try (MilauJmx jmx = new MilauJmx()) {
 *     jmx.register(server);
 *     jmx.register("jobs", storage);
 *     // ...
 * }
 * }</pre>
 *
 * <p>A server becomes {@code io.github.kigsmtua.milau:type=BackgroundJobServer,name="<server id>"}, a
 * {@link BackgroundJobServerMXBean}. A storage becomes
 * {@code io.github.kigsmtua.milau:type=JobStorage,name="<name>"}, a {@link JobStorageMXBean}. The names
 * are quoted, with {@link ObjectName#quote}. Thread-safe.
 */
public final class MilauJmx implements AutoCloseable {

    /** The domain of every MBean's name. */
    public static final String DOMAIN = "io.github.kigsmtua.milau";

    private static final Logger LOG = LoggerFactory.getLogger(MilauJmx.class);

    private final MBeanServer mbeans;
    private final ConcurrentLinkedQueue<ObjectName> registered = new ConcurrentLinkedQueue<>();

    /** Registers with the platform MBean server, the one JConsole and most agents read. */
    public MilauJmx() {
        this(ManagementFactory.getPlatformMBeanServer());
    }

    /**
     * Registers with another MBean server.
     *
     * @param mbeans the MBean server
     */
    public MilauJmx(MBeanServer mbeans) {
        this.mbeans = Objects.requireNonNull(mbeans, "mbeans");
    }

    /**
     * Registers a background job server, started or not. Its MBean stays until this object is closed,
     * also after the server is closed.
     *
     * @param server the server
     * @return the MBean's name
     * @throws IllegalStateException if the server is registered already
     */
    public ObjectName register(BackgroundJobServer server) {
        return register("BackgroundJobServer", server.info().id(), new ServerBean(server));
    }

    /**
     * Registers a storage, whose counts may be up to
     * {@link StorageCounts#DEFAULT_REFRESH_INTERVAL 15 seconds} old.
     *
     * @param name tells this storage from others in the same JVM
     * @param storage the storage
     * @return the MBean's name
     * @throws IllegalStateException if a storage is registered under this name already
     */
    public ObjectName register(String name, JobStorage storage) {
        return register(name, storage, StorageCounts.DEFAULT_REFRESH_INTERVAL);
    }

    /**
     * Registers a storage.
     *
     * @param name tells this storage from others in the same JVM
     * @param storage the storage
     * @param refreshInterval how old the counts may get; not negative
     * @return the MBean's name
     * @throws IllegalStateException if a storage is registered under this name already
     */
    public ObjectName register(String name, JobStorage storage, Duration refreshInterval) {
        return register("JobStorage", name, new StorageBean(new StorageCounts(storage, refreshInterval)));
    }

    private ObjectName register(String type, String name, Object bean) {
        ObjectName objectName;
        try {
            objectName = new ObjectName(DOMAIN + ":type=" + type + ",name=" + ObjectName.quote(name));
        } catch (MalformedObjectNameException e) {
            throw new IllegalArgumentException("not a usable MBean name: " + name, e);
        }
        try {
            mbeans.registerMBean(bean, objectName);
        } catch (JMException e) {
            throw new IllegalStateException("could not register MBean " + objectName, e);
        }
        registered.add(objectName);
        return objectName;
    }

    /** Unregisters every MBean this object registered. */
    @Override
    public void close() {
        for (ObjectName name = registered.poll(); name != null; name = registered.poll()) {
            try {
                mbeans.unregisterMBean(name);
            } catch (InstanceNotFoundException e) {
                LOG.debug("MBean {} was already unregistered", name, e);
            } catch (JMException e) {
                LOG.warn("Could not unregister MBean {}", name, e);
            }
        }
    }

    private record ServerBean(BackgroundJobServer server) implements BackgroundJobServerMXBean {

        @Override
        public String getId() {
            return server.info().id();
        }

        @Override
        public String getName() {
            return server.info().name();
        }

        @Override
        public List<String> getQueues() {
            return server.info().queues();
        }

        @Override
        public String getState() {
            return server.state().name();
        }

        @Override
        public boolean isPaused() {
            return server.isPaused();
        }

        @Override
        public boolean isMaster() {
            return server.isMaster();
        }

        @Override
        public int getWorkerCount() {
            return server.info().workerCount();
        }

        @Override
        public int getRunningJobCount() {
            return server.runningJobCount();
        }

        @Override
        public long getSucceededCount() {
            return server.statistics().succeeded();
        }

        @Override
        public long getRetriedCount() {
            return server.statistics().retried();
        }

        @Override
        public long getFailedCount() {
            return server.statistics().failed();
        }

        @Override
        public void pause() {
            server.pause();
        }

        @Override
        public void resume() {
            server.resume();
        }
    }

    private record StorageBean(StorageCounts counts) implements JobStorageMXBean {

        private long jobs(JobState state) {
            return counts.latest().map(snapshot -> snapshot.jobs().get(state)).orElse(-1L);
        }

        @Override
        public long getScheduledJobs() {
            return jobs(JobState.SCHEDULED);
        }

        @Override
        public long getEnqueuedJobs() {
            return jobs(JobState.ENQUEUED);
        }

        @Override
        public long getProcessingJobs() {
            return jobs(JobState.PROCESSING);
        }

        @Override
        public long getSucceededJobs() {
            return jobs(JobState.SUCCEEDED);
        }

        @Override
        public long getFailedJobs() {
            return jobs(JobState.FAILED);
        }

        @Override
        public long getDeletedJobs() {
            return jobs(JobState.DELETED);
        }

        @Override
        public long getServers() {
            return counts.latest().map(StorageCounts.Snapshot::servers).orElse(-1);
        }
    }
}
