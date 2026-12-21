package io.github.kigsmtua.milau.spring.boot;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The {@code milau.*} configuration properties. A server setting left unset keeps the default of
 * {@link io.github.kigsmtua.milau.core.server.BackgroundJobServer.Builder}.
 */
@ConfigurationProperties("milau")
public class MilauProperties {

    private final Storage storage = new Storage();
    private final Server backgroundJobServer = new Server();
    private final Metrics metrics = new Metrics();

    /** Creates the properties with their defaults; Spring binds them. */
    public MilauProperties() {
    }

    /**
     * Returns the storage settings.
     *
     * @return the {@code milau.storage.*} properties
     */
    public Storage getStorage() {
        return storage;
    }

    /**
     * Returns the background job server settings.
     *
     * @return the {@code milau.background-job-server.*} properties
     */
    public Server getBackgroundJobServer() {
        return backgroundJobServer;
    }

    /**
     * Returns the metrics settings.
     *
     * @return the {@code milau.metrics.*} properties
     */
    public Metrics getMetrics() {
        return metrics;
    }

    /** Which storage provider keeps the jobs. */
    public enum StorageType {
        /**
         * PostgreSQL if {@code milau-storage-postgres} is on the classpath and there is a DataSource;
         * else Redis if {@code milau-storage-redis} is on the classpath and there is a Jedis
         * {@code UnifiedJedis} or a Spring Data Redis connection factory; else in memory, with a
         * warning.
         */
        AUTO,
        /** PostgreSQL, through the application's DataSource. */
        POSTGRES,
        /** Redis, through the application's {@code UnifiedJedis} or Spring Data Redis connection factory. */
        REDIS,
        /** In memory: jobs are lost when the application stops, and not shared between instances. */
        MEMORY
    }

    /** The {@code milau.storage.*} properties. */
    public static class Storage {

        /** Which storage provider keeps the jobs. Ignored when the application defines a JobStorage bean. */
        private StorageType type = StorageType.AUTO;

        private final Postgres postgres = new Postgres();
        private final Redis redis = new Redis();

        /** Creates the properties with their defaults. */
        public Storage() {
        }

        /**
         * Returns which storage provider keeps the jobs.
         *
         * @return the storage type
         */
        public StorageType getType() {
            return type;
        }

        /**
         * Sets which storage provider keeps the jobs.
         *
         * @param type the storage type
         */
        public void setType(StorageType type) {
            this.type = type;
        }

        /**
         * Returns the PostgreSQL settings.
         *
         * @return the {@code milau.storage.postgres.*} properties
         */
        public Postgres getPostgres() {
            return postgres;
        }

        /**
         * Returns the Redis settings.
         *
         * @return the {@code milau.storage.redis.*} properties
         */
        public Redis getRedis() {
            return redis;
        }
    }

    /** The {@code milau.storage.postgres.*} properties. */
    public static class Postgres {

        /** The schema that holds Milau's tables; created if missing when migrations are applied. */
        private String schema = "public";

        /**
         * Whether to apply Milau's schema migrations on startup. When false, startup only checks that
         * they are applied.
         */
        private boolean applyMigrations = true;

        /** Creates the properties with their defaults. */
        public Postgres() {
        }

        /**
         * Returns the schema that holds Milau's tables.
         *
         * @return the schema name
         */
        public String getSchema() {
            return schema;
        }

        /**
         * Sets the schema that holds Milau's tables.
         *
         * @param schema the schema name
         */
        public void setSchema(String schema) {
            this.schema = schema;
        }

        /**
         * Tells whether migrations are applied on startup.
         *
         * @return whether migrations are applied
         */
        public boolean isApplyMigrations() {
            return applyMigrations;
        }

        /**
         * Sets whether migrations are applied on startup.
         *
         * @param applyMigrations whether migrations are applied
         */
        public void setApplyMigrations(boolean applyMigrations) {
            this.applyMigrations = applyMigrations;
        }
    }

    /** The {@code milau.storage.redis.*} properties. */
    public static class Redis {

        /** The prefix of every key Milau writes; storages under different prefixes share nothing. */
        private String keyPrefix = "milau";

        /**
         * The most connections Milau opens when it builds its own Jedis client from a Spring Data
         * Redis connection factory.
         */
        private int maxConnections = 32;

        /**
         * How long a Milau operation waits for a free connection of that client before it fails.
         */
        private Duration maxWait = Duration.ofSeconds(10);

        /** Creates the properties with their defaults. */
        public Redis() {
        }

        /**
         * Returns the key prefix.
         *
         * @return the prefix, without braces
         */
        public String getKeyPrefix() {
            return keyPrefix;
        }

        /**
         * Sets the key prefix.
         *
         * @param keyPrefix the prefix, without braces
         */
        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = keyPrefix;
        }

        /**
         * Returns the most connections of the client Milau builds.
         *
         * @return the pool size
         */
        public int getMaxConnections() {
            return maxConnections;
        }

        /**
         * Sets the most connections of the client Milau builds.
         *
         * @param maxConnections the pool size
         */
        public void setMaxConnections(int maxConnections) {
            this.maxConnections = maxConnections;
        }

        /**
         * Returns how long an operation waits for a free connection.
         *
         * @return the wait
         */
        public Duration getMaxWait() {
            return maxWait;
        }

        /**
         * Sets how long an operation waits for a free connection.
         *
         * @param maxWait the wait
         */
        public void setMaxWait(Duration maxWait) {
            this.maxWait = maxWait;
        }
    }

    /** The {@code milau.background-job-server.*} properties. */
    public static class Server {

        /**
         * Whether this application runs a background job server. When false it only creates jobs, for
         * other applications' servers to run.
         */
        private boolean enabled = true;

        /** The server's name, shown to people. Default the host name and process id. */
        private String name;

        /** The queues the server claims jobs from. */
        private List<String> queues = new ArrayList<>(List.of("default"));

        /** How many jobs run at once, each on a virtual thread. Default eight per available processor. */
        private Integer workerCount;

        /** How long a queue's poller waits after the queue ran dry. Default one second. */
        private Duration pollInterval;

        /** How long a claim or a lease renewal keeps a job from other servers. Default 30 seconds. */
        private Duration leaseDuration;

        /** How often the server records its heartbeat and takes or keeps the master lease. Default five seconds. */
        private Duration heartbeatInterval;

        /** How long a server may be silent before the master forgets it. Default four heartbeat intervals. */
        private Duration serverTimeout;

        /**
         * How long shutdown waits for running jobs before it interrupts them and hands them back. Default
         * 30 seconds. Keep it within spring.lifecycle.timeout-per-shutdown-phase.
         */
        private Duration shutdownTimeout;

        /** How long SUCCEEDED jobs are kept. Default 36 hours. */
        private Duration succeededRetention;

        /** How long DELETED jobs are kept, restorable. Default 36 hours. */
        private Duration deletedRetention;

        /**
         * How late a recurring job's slot may be scheduled before it counts as missed. Default one minute,
         * or a master takeover if that is longer.
         */
        private Duration missedRunThreshold;

        /** Creates the properties with their defaults. */
        public Server() {
        }

        /**
         * Tells whether this application runs a background job server.
         *
         * @return whether the server runs
         */
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether this application runs a background job server.
         *
         * @param enabled whether the server runs
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * Returns the server's name.
         *
         * @return the name, or {@code null} for the default
         */
        public String getName() {
            return name;
        }

        /**
         * Sets the server's name.
         *
         * @param name the name
         */
        public void setName(String name) {
            this.name = name;
        }

        /**
         * Returns the queues the server claims jobs from.
         *
         * @return the queue names
         */
        public List<String> getQueues() {
            return queues;
        }

        /**
         * Sets the queues the server claims jobs from.
         *
         * @param queues the queue names
         */
        public void setQueues(List<String> queues) {
            this.queues = queues;
        }

        /**
         * Returns how many jobs run at once.
         *
         * @return the worker count, or {@code null} for the default
         */
        public Integer getWorkerCount() {
            return workerCount;
        }

        /**
         * Sets how many jobs run at once.
         *
         * @param workerCount the worker count
         */
        public void setWorkerCount(Integer workerCount) {
            this.workerCount = workerCount;
        }

        /**
         * Returns the poll interval.
         *
         * @return the interval, or {@code null} for the default
         */
        public Duration getPollInterval() {
            return pollInterval;
        }

        /**
         * Sets the poll interval.
         *
         * @param pollInterval the interval
         */
        public void setPollInterval(Duration pollInterval) {
            this.pollInterval = pollInterval;
        }

        /**
         * Returns the lease duration.
         *
         * @return the duration, or {@code null} for the default
         */
        public Duration getLeaseDuration() {
            return leaseDuration;
        }

        /**
         * Sets the lease duration.
         *
         * @param leaseDuration the duration
         */
        public void setLeaseDuration(Duration leaseDuration) {
            this.leaseDuration = leaseDuration;
        }

        /**
         * Returns the heartbeat interval.
         *
         * @return the interval, or {@code null} for the default
         */
        public Duration getHeartbeatInterval() {
            return heartbeatInterval;
        }

        /**
         * Sets the heartbeat interval.
         *
         * @param heartbeatInterval the interval
         */
        public void setHeartbeatInterval(Duration heartbeatInterval) {
            this.heartbeatInterval = heartbeatInterval;
        }

        /**
         * Returns the server timeout.
         *
         * @return the timeout, or {@code null} for the default
         */
        public Duration getServerTimeout() {
            return serverTimeout;
        }

        /**
         * Sets the server timeout.
         *
         * @param serverTimeout the timeout
         */
        public void setServerTimeout(Duration serverTimeout) {
            this.serverTimeout = serverTimeout;
        }

        /**
         * Returns the shutdown timeout.
         *
         * @return the timeout, or {@code null} for the default
         */
        public Duration getShutdownTimeout() {
            return shutdownTimeout;
        }

        /**
         * Sets the shutdown timeout.
         *
         * @param shutdownTimeout the timeout
         */
        public void setShutdownTimeout(Duration shutdownTimeout) {
            this.shutdownTimeout = shutdownTimeout;
        }

        /**
         * Returns how long SUCCEEDED jobs are kept.
         *
         * @return the retention, or {@code null} for the default
         */
        public Duration getSucceededRetention() {
            return succeededRetention;
        }

        /**
         * Sets how long SUCCEEDED jobs are kept.
         *
         * @param succeededRetention the retention
         */
        public void setSucceededRetention(Duration succeededRetention) {
            this.succeededRetention = succeededRetention;
        }

        /**
         * Returns how long DELETED jobs are kept.
         *
         * @return the retention, or {@code null} for the default
         */
        public Duration getDeletedRetention() {
            return deletedRetention;
        }

        /**
         * Sets how long DELETED jobs are kept.
         *
         * @param deletedRetention the retention
         */
        public void setDeletedRetention(Duration deletedRetention) {
            this.deletedRetention = deletedRetention;
        }

        /**
         * Returns the missed-run threshold.
         *
         * @return the threshold, or {@code null} for the default
         */
        public Duration getMissedRunThreshold() {
            return missedRunThreshold;
        }

        /**
         * Sets the missed-run threshold.
         *
         * @param missedRunThreshold the threshold
         */
        public void setMissedRunThreshold(Duration missedRunThreshold) {
            this.missedRunThreshold = missedRunThreshold;
        }
    }

    /** The {@code milau.metrics.*} properties. */
    public static class Metrics {

        /** Whether to publish Milau's Micrometer metrics, when Micrometer is on the classpath. */
        private boolean enabled = true;

        /**
         * How old the job counts by state and the server count may get before they are read from
         * storage again. Each read counts the jobs of every state.
         */
        private Duration refreshInterval = Duration.ofSeconds(15);

        /** Creates the properties with their defaults. */
        public Metrics() {
        }

        /**
         * Tells whether the metrics are published.
         *
         * @return whether the metrics are published
         */
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether the metrics are published.
         *
         * @param enabled whether the metrics are published
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * Returns how old the storage counts may get.
         *
         * @return the refresh interval
         */
        public Duration getRefreshInterval() {
            return refreshInterval;
        }

        /**
         * Sets how old the storage counts may get.
         *
         * @param refreshInterval the refresh interval
         */
        public void setRefreshInterval(Duration refreshInterval) {
            this.refreshInterval = refreshInterval;
        }
    }
}
